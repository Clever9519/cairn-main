package com.cairnlabs.core.ui

/**
 * Help and Privacy's Licences page on iPhone (build 21, Owner's yes): the notices the open-source parts of the app ask
 * to be shown with it, in the policy's shape so the same sheet draws it. The scanner's model and its training data are
 * as in `docs/licenses/` (Android keeps those files in its assets and shows no page). The MIT and ISC texts are the
 * licences' own words; [MIT] is checked against `docs/licenses/scanic-MIT.txt` by `IosLicencesSourceTest`.
 *
 * Not yet complete for the App Store: the Apache 2.0 and BSD parts (Kotlin, Compose Multiplatform, Skia, the libsodium
 * bindings) are named but their full texts are not here. Release prep generates the whole list.
 */
object IphoneLicencesText {
    const val TITLE = "Licences"

    internal const val MIT =
        "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated " +
            "documentation files (the \"Software\"), to deal in the Software without restriction, including without " +
            "limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of " +
            "the Software, and to permit persons to whom the Software is furnished to do so, subject to the following " +
            "conditions:"

    internal const val MIT_NOTICE =
        "The above copyright notice and this permission notice shall be included in all copies or substantial " +
            "portions of the Software."

    internal const val MIT_WARRANTY =
        "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT " +
            "LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO " +
            "EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER " +
            "IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR " +
            "THE USE OR OTHER DEALINGS IN THE SOFTWARE."

    internal const val ISC =
        "Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is " +
            "hereby granted, provided that the above copyright notice and this permission notice appear in all copies."

    internal const val ISC_WARRANTY =
        "THE SOFTWARE IS PROVIDED \"AS IS\" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE " +
            "INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE " +
            "FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS " +
            "OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING " +
            "OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE."

    val sections: List<IphonePrivacyPolicyText.Section> = listOf(
        IphonePrivacyPolicyText.Section(
            "Open-source parts",
            listOf(
                "Cairn uses the open-source work below, as each licence allows. Everything here runs only on your iPhone and is never downloaded.",
            ),
        ),
        IphonePrivacyPolicyText.Section(
            "Page-corner model",
            listOf(
                "Doc Scan finds a page's corners with doccornernet_lean from scanic by marquaye, converted to Core ML and used unchanged otherwise.",
                "scanic: MIT License, Copyright (c) 2025 marquaye.",
                "Its network is DocCornerNet-CoordClass: MIT License, Copyright (c) 2024.",
            ),
        ),
        IphonePrivacyPolicyText.Section(
            "Training data credited",
            listOf(
                "The model's weights were trained on pictures that include these collections:",
                "SmartDoc 2015, challenge 1 (ICDAR 2015 smartphone document capture competition), CC BY 4.0.",
                "COCO (Common Objects in Context), images and annotations CC BY 4.0 (Lin et al., \"Microsoft COCO: Common Objects in Context\", 2014).",
                "MIDV-500 (Arlazarov et al., \"MIDV-500: a dataset for identity document analysis and recognition on mobile devices in video stream\", 2019), whose document pictures come from Wikimedia Commons under open licences.",
            ),
        ),
        IphonePrivacyPolicyText.Section("MIT License", listOf(MIT, MIT_NOTICE, MIT_WARRANTY)),
        IphonePrivacyPolicyText.Section(
            "libsodium",
            listOf(
                "The encryption. ISC License, Copyright (c) 2013-2025 Frank Denis.",
                ISC,
                ISC_WARRANTY,
            ),
        ),
        IphonePrivacyPolicyText.Section(
            "Also built with",
            listOf(
                "Kotlin and kotlinx libraries (JetBrains), Compose Multiplatform (JetBrains and Google) and the Kotlin libsodium bindings (Ugljesa Jovanovic): Apache License 2.0.",
                "Skia (Google): BSD 3-Clause License.",
            ),
        ),
        // Build 23 (release prep): the licences' own words, as Apache 2.0 section 4 and the BSD notice ask.
        IphonePrivacyPolicyText.Section("Skia: BSD 3-Clause License", IphoneLicenceFullTexts.SKIA_BSD),
        IphonePrivacyPolicyText.Section("Apache License 2.0", IphoneLicenceFullTexts.APACHE_2),
    )
}
