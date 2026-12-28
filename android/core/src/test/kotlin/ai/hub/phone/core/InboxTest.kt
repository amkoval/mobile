package ai.hub.phone.core

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InboxTest {
    private val json = """{"at":"2026-12-20T17:00:00.000Z","bridge_alive":true,"automations_stopped":false,"hands_free_until":"2026-12-20T21:00:00.000Z","key":"approved",
        "waiting":[
          {"kind":"permission","id":"t1","request_id":"r1","check":"c1","title":"Retries","text":"git push","risk":"high","way":"wait","expires_at":"2026-12-20T17:02:00.000Z"},
          {"kind":"permission","id":"t2","request_id":"r2","check":"c2","title":"Docs","text":"npm test","risk":"medium","way":"say-yes","say":"Docs wants to run the tests."},
          {"kind":"question","id":"t3","check":"c3","title":"Name","text":"Which name?","way":"wait","say":"must not be used"},
          {"kind":"something_new","id":"t4","check":"c4"},
          {"kind":"message","id":"m1","check":"c5","title":"Message from release","text":"Ship it?","way":"wait"}],
        "running":[{"id":"t2","title":"Docs","state":"running","progress":null}]}"""

    @Test fun readsTheHubsAnswer() {
        val inbox = Inbox.parse(json)
        assertEquals(listOf("t1", "t2", "t3", "m1"), inbox.waiting.map { it.id })
        assertEquals("4 waiting · 1 running", inbox.summary())
        assertEquals(KeyState.APPROVED, inbox.key)
        assertEquals(listOf(true, false, false, false), inbox.waiting.map { it.highRisk })
        assertEquals(listOf(true, true, false, false), inbox.waiting.map { it.asks })
        assertNull(inbox.waiting[2].say)
        assertTrue(inbox.handsFree(inbox.atMs) && !inbox.handsFree(inbox.handsFreeUntilMs!!))
    }

    private val card = "AI Hub on HOME asks to run this once.\n| Remove-Item C:\\old"
    private val hash = MessageDigest.getInstance("SHA-256").digest(card.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun command(check: String = hash, way: String = "wait") = Inbox.parse(
        """{"at":"2026-12-20T17:00:00.000Z","key":"approved","confirm_key":"pending","waiting":[
          {"kind":"permission","id":"t1","request_id":"r1","check":"$check","title":"Cleanup","text":${kotlinx.serialization.json.JsonPrimitive(card)},"risk":"low","way":"$way","say":"May I?","confirm":true}],
          "commands":[{"id":"c1","title":"Cleanup","command":"Remove-Item C:\\old","state":"done","asked_by":"session","requested_at":"2026-12-20T16:00:00.000Z","outcome":"exit code 0","output":"ok"},{"title":"no id"}]}""",
    )

    @Test fun aCommandIsAllowedOnlyByATapOnItsOwnText() {
        val inbox = command(way = "say-yes")
        val item = inbox.waiting.single()
        assertTrue(item.confirm && item.highRisk && item.intact)
        assertNull(item.say)
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"permission","id":"t1","request_id":"r1","check":"$hash","decision":"allow"}""", Answers.decision(item, true, Via.TAP, 5))
        assertFailsWith<IllegalArgumentException> { Answers.decision(item, true, Via.VOICE, 5) }
        val changed = command(check = "0".repeat(64)).waiting.single()
        assertTrue(!changed.intact)
        assertFailsWith<IllegalArgumentException> { Answers.decision(changed, true, Via.TAP, 5) }
        assertTrue("deny" in Answers.decision(changed, false, Via.TAP, 5))
        assertEquals(KeyState.PENDING, inbox.confirmKey)
        assertNull(Inbox.parse(json).confirmKey)
        assertEquals(listOf("exit code 0" to "ok"), inbox.commands.map { it.outcome to it.output })
    }

    /** The admin service of the home computer has the same case. */
    @Test fun theKeyNumberIsTheOneTheInstallerShows() = assertEquals(
        "A9PBS6V6HW2KT4K6MGE8",
        KeyNumber.of("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEaxfR8uEsQkf4vOblY6RA8ncDfYEt6zOg9KE5RdiYwpZP40Li/hp/m47n60p8D54WK84zV2sxXs7LtkBoN79R9Q=="),
    )

    private val link = "https://accounts.google.com/o/oauth2/auth?response_type=code&client_id=32555940559.apps.googleusercontent.com" +
        "&redirect_uri=https%3A%2F%2Fsdk.cloud.google.com%2Fauthcode.html&scope=openid&code_challenge=${"a".repeat(43)}&code_challenge_method=S256"

    @Test fun aCodeIsSealedForTheKeyOnTheAllowedCard() {
        val pair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
        val public = java.util.Base64.getEncoder().encodeToString(pair.public.encoded)
        val item = Inbox.parse("""{"at":"2026-12-20T17:00:00.000Z","waiting":[{"kind":"code","id":"c1","check":"c9","title":"Google Cloud sign-in","text":"Open it","way":"wait","url":"$link","public_key":"$public"}]}""").waiting.single()
        assertTrue(!item.asks && !item.highRisk && SignInCode.linkOk(item.url))
        val number = SignInCode.keyOf(item)!!
        fun card(text: String) = InboxItem(ItemKind.PERMISSION, "t1", "r1", MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }, "t", text, confirm = true)
        val allowed = card("What it does: sign in\nCode key: $number\nAsked by: x")
        assertEquals(number, SignInCode.keyOn(allowed))
        assertNull(SignInCode.keyOn(allowed.copy(check = "0")))
        assertNull(SignInCode.keyOn(allowed.copy(confirm = false)))
        assertNull(SignInCode.keyOn(card("| Code key: $number")))
        assertNull(SignInCode.keyOf(item.copy(publicKey = "not base64")))
        val code = "4/0AeanS0-test_code"
        val sealed = SignInCode.seal(item, code)
        val answer = Answers.code(item, sealed, 5)
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"code","id":"c1","check":"c9","sealed":"$sealed"}""", answer)
        assertTrue(code !in answer)
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, pair.private, javax.crypto.spec.OAEPParameterSpec("SHA-256", "MGF1", java.security.spec.MGF1ParameterSpec.SHA256, javax.crypto.spec.PSource.PSpecified.DEFAULT))
        assertEquals(code, cipher.doFinal(java.util.Base64.getDecoder().decode(sealed)).decodeToString())
        assertFailsWith<IllegalArgumentException> { SignInCode.seal(item, "two words of text") }
        assertFailsWith<IllegalArgumentException> { Answers.reply(item, code, Via.TAP, 5) }
    }

    @Test fun onlyGooglesOwnPageMayShowTheCode() = listOf(
        null, "", "http" + link.removePrefix("https"), link.replace("accounts.google.com", "accounts.google.com.evil.example"),
        link.replace("accounts.google.com", "accounts.google.com@evil.example"), link.replace("sdk.cloud.google.com", "evil.example"),
        link.replace("32555940559", "1"), link.replace("S256", "plain"), "$link&client_id=1", "$link#x",
    ).forEach { assertTrue(!SignInCode.linkOk(it), "$it") }

    @Test fun anUnknownRiskIsHigh() = assertTrue(Inbox.parse(json).waiting[0].copy(risk = null).highRisk)

    @Test fun signsExactlyWhatTheHubChecks() {
        val (push, test, question, message) = Inbox.parse(json).waiting
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"permission","id":"t1","request_id":"r1","check":"c1","decision":"deny"}""", Answers.decision(push, false, Via.TAP, 5))
        assertEquals("""{"v":1,"at":5,"via":"voice","kind":"permission","id":"t2","request_id":"r2","check":"c2","decision":"allow"}""", Answers.decision(test, true, Via.VOICE, 5))
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"question","id":"t3","check":"c3","answer":"Say \"Hub\""}""", Answers.reply(question, "Say \"Hub\"", Via.TAP, 5))
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"hands_free","on":true}""", Answers.handsFree(true, 5))
        assertFailsWith<IllegalArgumentException> { Answers.decision(question, true, Via.TAP, 5) }
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"message","id":"m1","check":"c5","answer":"Yes"}""", Answers.reply(message, "Yes", Via.TAP, 5))
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"message","id":"m1","check":"c5","done":true}""", Answers.done(message, 5))
        assertFailsWith<IllegalArgumentException> { Answers.done(question, 5) }
        assertFailsWith<IllegalArgumentException> { Answers.decision(message, true, Via.TAP, 5) }
    }

    @Test fun thePushOnlySaysToLook() {
        assertEquals(Received.InboxChanged(true), Commands.parse(mapOf("type" to "ai_hub_inbox", "urgent" to "true"), 0))
        assertEquals(Received.InboxChanged(false), Commands.parse(mapOf("type" to "ai_hub_inbox"), 0))
    }
}

class SelfUpdateTest {
    private val apk = "new app".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val base = "https://example.com/r/latest"
    private val file = java.io.File.createTempFile("update", ".apk").apply { deleteOnExit() }

    private fun run(own: Long, url: String = "$base/app.apk", hash: String = sha) = SelfUpdate("$base/app.apk.json", own) {
        (if (it.endsWith(".json")) """{"version_code":7,"version_name":"0.1.7","url":"$url","sha256":"$hash"}""".toByteArray() else apk).inputStream()
    }.fetch(file)

    @Test fun fetchesOnlyANewerOne() {
        assertNull(run(7))
        assertEquals("0.1.7", run(6)!!.versionName)
        assertEquals("new app", file.readText())
    }

    @Test fun refusesAnotherPlaceOrAnotherFile() {
        assertFailsWith<ActionError> { run(6, url = "https://example.com/r/other/app.apk") }
        assertFailsWith<ActionError> { run(6, hash = "0".repeat(64)) }
        assertTrue(!file.exists())
    }
}
