package ai.hub.desktop

import ai.hub.app.host.Code
import io.nayuki.qrcodegen.QrCode

/** With the least error correction: larger squares help a camera more, and a screen has no stains. */
internal fun qrCode(text: String): Code = QrCode.encodeText(text, QrCode.Ecc.LOW).let { code -> Code(code.size, code::getModule) }