package io.github.omegadestroyer.pairfree.shell

/**
 * What this build calls itself. PearPair is a fork of PairFree by Omega-Destroyer (https://github.com/Omega-Destroyer/PairFree)
 * that adds the macOS app; the code keeps PairFree's package names so that upstream's changes merge cleanly, and only what a
 * user sees carries the fork's name: window and menu titles, the program and settings file names, and where updates come from.
 */
object Brand {
    /** The name on the window, the menus, the program and the settings file. */
    const val NAME = "PearPair"

    /** The project this is a fork of, as its own texts name it. */
    const val UPSTREAM_NAME = "PairFree"
    const val UPSTREAM_AUTHOR = "Omega-Destroyer"
    const val UPSTREAM_URL = "https://github.com/Omega-Destroyer/PairFree"

    /** The fork's repository on GitHub: its releases are the updates, its issues take the reports. */
    const val REPOSITORY = "mlaify/PearPair"
    const val ISSUES_URL = "https://github.com/$REPOSITORY/issues"

    /** The application id GTK and the desktop file use on Linux. */
    const val LINUX_APP_ID = "io.github.mlaify.PearPair"

    /** [text] with upstream's name replaced by this build's: the shared texts say PairFree wherever they name the app. */
    fun named(text: String): String = text.replace(UPSTREAM_NAME, NAME)
}
