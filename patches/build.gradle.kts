group = "app.gboard.cafe"

patches {
    about {
        name = "Gboard QFPZWG Keyboard Layout"
        description = "Applies only the qfpzwglduh / asryjneio / tcxvbkm native keyboard layout."
        source = "https://github.com/k00byme/gboard-colemak-patch."
        author = "k00byme"
        contact = "https://github.com/k00byme"
        website = "https://github.com/k00byme/gboard-colemak-patch."
        license = "GPLv3"
    }
}

dependencies {
    compileOnly(libs.gson)
}
