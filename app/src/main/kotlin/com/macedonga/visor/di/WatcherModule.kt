package com.macedonga.visor.di

import com.macedonga.visor.data.assistant.CustomWakePhraseKeeper
import com.macedonga.visor.data.assistant.MuseWakeWordKeeper
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.features.CameraKeeper
import com.macedonga.visor.data.features.FocusOnWear
import com.macedonga.visor.data.features.LandscapeKeeper
import com.macedonga.visor.data.gallery.AutoImporter
import com.macedonga.visor.data.gallery.PlaceNotes
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.internet.InternetSwitch
import com.macedonga.visor.data.language.AssistantConfigKeeper
import com.macedonga.visor.data.maps.Navigation
import com.macedonga.visor.data.notifications.PhoneContacts
import com.macedonga.visor.data.phone.PhoneSharing
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/** What the glasses' service starts with each session. */
@Module
@InstallIn(SingletonComponent::class)
interface WatcherModule {
    @Binds @IntoSet fun contacts(it: PhoneContacts): SessionWatcher
    @Binds @IntoSet fun sharing(it: PhoneSharing): SessionWatcher
    @Binds @IntoSet fun navigation(it: Navigation): SessionWatcher
    @Binds @IntoSet fun internet(it: InternetSwitch): SessionWatcher
    @Binds @IntoSet fun places(it: PlaceNotes): SessionWatcher
    @Binds @IntoSet fun autoImport(it: AutoImporter): SessionWatcher
    @Binds @IntoSet fun assistantConfig(it: AssistantConfigKeeper): SessionWatcher
    @Binds @IntoSet fun developer(it: DefaultDeveloperRepository): SessionWatcher
    @Binds @IntoSet fun camera(it: CameraKeeper): SessionWatcher
    @Binds @IntoSet fun muse(it: MuseWakeWordKeeper): SessionWatcher
    @Binds @IntoSet fun wakePhrase(it: CustomWakePhraseKeeper): SessionWatcher
    @Binds @IntoSet fun focusOnWear(it: FocusOnWear): SessionWatcher
    @Binds @IntoSet fun landscape(it: LandscapeKeeper): SessionWatcher
}
