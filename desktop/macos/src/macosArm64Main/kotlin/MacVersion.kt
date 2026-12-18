package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.APP_VERSION

/**
 * The count of PearPair's Mac releases on top of one PairFree version: raise it for each Mac release, and set it back to 1 when
 * PairFree's own version (shell/AppVersion.kt) moves. The app's build.gradle.kts reads this line for the bundle's version.
 */
internal const val MAC_REVISION = 1

/** The Mac app's version: PairFree's, then [MAC_REVISION]. A release's tag is `v` and this. */
internal const val MAC_VERSION = "$APP_VERSION.$MAC_REVISION"
