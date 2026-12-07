package com.skilledservices.platform.communication.application

import java.text.Normalizer

internal object MessageContactInfo {
    private val invisibleCharacters = Regex("""\p{Cf}""")
    private val explicitLink = Regex("""(?:\b(?:[a-z][a-z0-9+.-]*://|mailto:|tel:|www\.))\S+""", RegexOption.IGNORE_CASE)
    private val domainOrEmail = Regex(
        """(?<![\p{L}\p{N}-])(?:[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?\.){1,126}\p{L}{2,63}(?![\p{L}\p{N}-])""",
    )
    private val phone = Regex(
        """(?<![\p{L}\p{N}+])\+?\(?\p{Nd}(?:[\p{Zs}().\p{Pd}]*\p{Nd}){8,14}(?![\p{L}\p{N}]|[\p{Zs}().\p{Pd}]*\p{Nd})""",
    )

    fun containsContactInfo(body: String): Boolean {
        val normalized = Normalizer.normalize(body, Normalizer.Form.NFKC).replace(invisibleCharacters, "")
        return explicitLink.containsMatchIn(normalized) ||
            domainOrEmail.containsMatchIn(normalized) ||
            phone.containsMatchIn(normalized)
    }
}
