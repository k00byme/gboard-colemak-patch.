group = "app.k00byme.morphe"

patches {
    about {
        name = "K00byme Morphe Patches"
        description = "Morphe extensions for Gboard and Game Screen Translate."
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
