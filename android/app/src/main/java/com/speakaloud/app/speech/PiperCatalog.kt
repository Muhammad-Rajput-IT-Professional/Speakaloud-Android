package com.speakaloud.app.speech

/** Pinned sherpa-onnx conversions; speaker IDs come from Piper's published VCTK configuration. */
internal object PiperCatalog {
    val voices: List<LocalVoice> = buildList {
        fun voice(name: String, model: String, size: Long, sha: String,
                  gender: VoiceGender = VoiceGender.NOT_PROVIDED) {
            val quality = if (model.endsWith("-high")) "High" else "Medium"
            add(LocalVoice(VoiceChoice("piper:$model:full", "$name · $quality · Full quality", "piper",
                languageTag = model.substringBefore('-').replace('_', '-'), gender = gender),
                ModelAsset("vits-piper-$model.tar.bz2", size, sha)))
        }
        voice("Alan", "en_GB-alan-medium", 67220121,
            "a48d4017da0f77668b27bed63fe6e04dd64c6397e1fadad4f460efb0ef7c9012", VoiceGender.MALE)
        voice("Alba", "en_GB-alba-medium", 67212349,
            "fcd45962906933eec4431d3688f7d74aaac8713c87c6717f91fd3b23463aa1a1", VoiceGender.FEMALE)
        voice("Amy", "en_US-amy-medium", 67223746,
            "9a5d1fc497f85e8022b785bff5f8105203b1e33099ee6265203efc70b0cb0264", VoiceGender.FEMALE)
        voice("Bryce", "en_US-bryce-medium", 67278133,
            "f35bb77ddecdf229798e850d1c77ded839d4179879be8b90da5f82e7beb538f2")
        voice("Cori", "en_GB-cori-medium", 67257412,
            "49c9a5361bbdd95d7ca9687c4de11e5908481f65e7c7c368960df79949fdac2b", VoiceGender.FEMALE)
        voice("Cori", "en_GB-cori-high", 115574061,
            "42922f07738fcde2e49eed4e959635692f73b933de35a6b7c1010162ff566292", VoiceGender.FEMALE)
        voice("Jenny", "en_GB-jenny_dioco-medium", 67225842,
            "a0888024569bafbefc05a4b48ddf8419d8dbbf3205f4af37cf7c6f1a87cc20c5", VoiceGender.FEMALE)
        voice("HFC female", "en_US-hfc_female-medium", 67228166,
            "3fffdceb0c65bd9415a085d09c3cb88cc82f9d74a6ca453f8ce7fc5eaee81ff8", VoiceGender.FEMALE)
        voice("HFC male", "en_US-hfc_male-medium", 67214049,
            "76388f84acfca8ba5c0ed1636a26ada14c598abd52e76f110d4756fe326fc5f2", VoiceGender.MALE)
        voice("Joe", "en_US-joe-medium", 67169394,
            "261b903a1fb2ce621e2b5b14233cd41223c3b9f9590f896c11daee4df22d9bd3")
        voice("John", "en_US-john-medium", 67249181,
            "d90362cfa48e429d3096f644785184446145b6e38216f2eaf4c0601b8aad5a36")
        voice("Kristin", "en_US-kristin-medium", 67259230,
            "c2206f572df2956c50b1ae3367eebce3853c663e890cba8048cd62b1e4dbe6c7")
        voice("Lessac", "en_US-lessac-medium", 67230653,
            "9e3febfacf0abf4270172d2958bcec246032b7e88efc2720840cc80c93de334e", VoiceGender.FEMALE)
        voice("Lessac", "en_US-lessac-high", 115545841,
            "8619d204c7005866fe4f420181dfa79622af6a6222389f0b0818d2af31e0db0e", VoiceGender.FEMALE)
        voice("LJ Speech", "en_US-ljspeech-medium", 67169893,
            "3dfb4b759d8be032a4903a9538d128b0fda2a06ab1de6cbc2d93a97e2dd83dba", VoiceGender.FEMALE)
        voice("LJ Speech", "en_US-ljspeech-high", 115817679,
            "00c6408d2409050312193b0d40ae07fde28af7d3d45a56efcc55440db516b935", VoiceGender.FEMALE)
        voice("Norman", "en_US-norman-medium", 67203672,
            "1f32065d480abe9abc7c7f91442125d0b34c1cc065d1e600466cac408eabf3b8")
        voice("Northern English male", "en_GB-northern_english_male-medium", 67210490,
            "2bb2c1e709f58c11f17c693b3b38f500e110e7f54f2651774ec48b8d41f12c55", VoiceGender.MALE)
        voice("Ryan", "en_US-ryan-medium", 67213100,
            "c546af78b6395b4e7c4ce1ed899438b64426a362f5d4ec5fecd090ded9ad7505", VoiceGender.MALE)
        voice("Ryan", "en_US-ryan-high", 115630708,
            "6a71edf4d308b9cb2eaeadc8d1f3c6bf96120ecb7fe52c29a2b6e139c59760ed", VoiceGender.MALE)
        voice("Southern English female", "en_GB-southern_english_female-medium", 80275090,
            "cea2dcbe8a8e2a44a4bab6824e10dc38fcd5cf84458e8b3f3e5be1c5fb804512", VoiceGender.FEMALE)
        voice("Southern English male", "en_GB-southern_english_male-medium", 80299212,
            "f5525a6fd9a2fc0ab930ea70da6e3bcf207922a9f701acb0324ba2f59e4ca9ba", VoiceGender.MALE)

        val vctk = ModelAsset("vits-piper-en_GB-vctk-medium.tar.bz2", 80488085,
            "abafd35bdab0a72a3c6b947228ae3cccdf3624db83313c77d1abb5cbc75e1f64")
        // Model speaker indices are not the numeric order of the VCTK speaker names.
        val speakers = """
            p239 p236 p264 p250 p259 p247 p261 p263 p283 p286 p274 p276 p270 p281 p277 p231
            p271 p238 p257 p273 p284 p329 p361 p287 p360 p374 p376 p310 p304 p334 p340 p323
            p347 p330 p308 p314 p317 p339 p311 p294 p305 p266 p335 p318 p351 p333 p313 p316
            p244 p307 p363 p336 p297 p312 p267 p275 p295 p258 p288 p301 p232 p292 p272 p280
            p278 p341 p268 p298 p299 p279 p285 p326 p300 s5 p230 p345 p254 p269 p293 p252
            p262 p243 p227 p343 p255 p229 p240 p248 p253 p233 p228 p282 p251 p246 p234 p226
            p260 p245 p241 p303 p265 p306 p237 p249 p256 p302 p364 p225 p362
        """.trim().split(Regex("\\s+"))
        speakers.forEachIndexed { sid, name ->
            add(LocalVoice(VoiceChoice("piper:en_GB-vctk-medium:full:$name",
                "VCTK $name · Medium · Full quality", "piper", languageTag = "en-GB"), vctk, sid))
        }
    }
}
