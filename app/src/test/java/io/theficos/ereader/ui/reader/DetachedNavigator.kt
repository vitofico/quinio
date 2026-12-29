package io.theficos.ereader.ui.reader

import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Publication

/** A navigator that is never shown, for code that only asks whether there is one. */
internal fun detachedNavigator(publication: Publication): EpubNavigatorFragment =
    EpubNavigatorFactory(publication).createFragmentFactory(initialLocator = null)
        .instantiate(EpubNavigatorFragment::class.java.classLoader!!, EpubNavigatorFragment::class.java.name) as EpubNavigatorFragment
