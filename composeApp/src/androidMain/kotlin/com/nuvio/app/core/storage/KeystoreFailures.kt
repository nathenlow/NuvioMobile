package com.nuvio.app.core.storage

import android.security.keystore.KeyPermanentlyInvalidatedException
import javax.crypto.AEADBadTagException

/**
 * Whether a stored credential can never be decrypted again. Other errors come from a Keystore that is
 * briefly unavailable, and the credential has to survive those.
 */
internal fun Throwable.isPermanentDecryptFailure(): Boolean =
    this is AEADBadTagException ||
        this is KeyPermanentlyInvalidatedException ||
        this is IllegalArgumentException
