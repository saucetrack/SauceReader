package org.koitharu.kotatsu.scrobbling

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.ElementsIntoSet
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.network.CloudFlareInterceptor
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.TrackerRateLimitInterceptor
import org.koitharu.kotatsu.scrobbling.common.data.TrackerRateLimitRegistry
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import org.koitharu.kotatsu.scrobbling.mal.data.MALAuthenticator
import org.koitharu.kotatsu.scrobbling.mal.data.MALInterceptor
import org.koitharu.kotatsu.scrobbling.mal.domain.MALScrobbler
import org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesAuthenticator
import org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesInterceptor
import org.koitharu.kotatsu.scrobbling.mangaupdates.domain.MangaUpdatesScrobbler
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackAuthenticator
import org.koitharu.kotatsu.scrobbling.saucetrack.data.SauceTrackInterceptor
import org.koitharu.kotatsu.scrobbling.saucetrack.domain.SauceTrackScrobbler
import javax.inject.Singleton

/**
 * SauceReader trackers are only SauceTrack, MangaUpdates and MyAnimeList. Upstream DropSauce's
 * AniList, Kitsu, Shikimori, MangaBaka and Comick scrobblers were removed in this fork.
 */
@Module
@InstallIn(SingletonComponent::class)
object ScrobblingModule {

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.MAL)
	fun provideMALHttpClient(
		@BaseHttpClient baseHttpClient: OkHttpClient,
		authenticator: MALAuthenticator,
		@ScrobblerType(ScrobblerService.MAL) storage: ScrobblerStorage,
		rateLimits: TrackerRateLimitRegistry,
	): OkHttpClient = baseHttpClient.newBuilder().apply {
		authenticator(authenticator)
		addInterceptor(MALInterceptor(storage))
		addInterceptor(TrackerRateLimitInterceptor(rateLimits.limiter(ScrobblerService.MAL)))
		addInterceptor(CloudFlareInterceptor())
	}.build()

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.SAUCETRACK)
	fun provideSauceTrackHttpClient(
		@BaseHttpClient baseHttpClient: OkHttpClient,
		authenticator: SauceTrackAuthenticator,
		@ScrobblerType(ScrobblerService.SAUCETRACK) storage: ScrobblerStorage,
		rateLimits: TrackerRateLimitRegistry,
	): OkHttpClient = baseHttpClient.newBuilder().apply {
		authenticator(authenticator)
		addInterceptor(SauceTrackInterceptor(storage))
		addInterceptor(TrackerRateLimitInterceptor(rateLimits.limiter(ScrobblerService.SAUCETRACK)))
		addInterceptor(CloudFlareInterceptor())
	}.build()

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.MANGAUPDATES)
	fun provideMangaUpdatesHttpClient(
		@BaseHttpClient baseHttpClient: OkHttpClient,
		authenticator: MangaUpdatesAuthenticator,
		@ScrobblerType(ScrobblerService.MANGAUPDATES) storage: ScrobblerStorage,
		rateLimits: TrackerRateLimitRegistry,
	): OkHttpClient = baseHttpClient.newBuilder().apply {
		authenticator(authenticator)
		addInterceptor(MangaUpdatesInterceptor(storage))
		addInterceptor(TrackerRateLimitInterceptor(rateLimits.limiter(ScrobblerService.MANGAUPDATES)))
		addInterceptor(CloudFlareInterceptor())
	}.build()

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.MAL)
	fun provideMALStorage(
		@ApplicationContext context: Context,
	): ScrobblerStorage = ScrobblerStorage(context, ScrobblerService.MAL)

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.SAUCETRACK)
	fun provideSauceTrackStorage(
		@ApplicationContext context: Context,
	): ScrobblerStorage = ScrobblerStorage(context, ScrobblerService.SAUCETRACK)

	@Provides
	@Singleton
	@ScrobblerType(ScrobblerService.MANGAUPDATES)
	fun provideMangaUpdatesStorage(
		@ApplicationContext context: Context,
	): ScrobblerStorage = ScrobblerStorage(context, ScrobblerService.MANGAUPDATES)

	@Provides
	@ElementsIntoSet
	fun provideScrobblers(
		malScrobbler: MALScrobbler,
		sauceTrackScrobbler: SauceTrackScrobbler,
		mangaUpdatesScrobbler: MangaUpdatesScrobbler,
	): Set<@JvmSuppressWildcards Scrobbler> = setOf(
		sauceTrackScrobbler,
		mangaUpdatesScrobbler,
		malScrobbler,
	)
}
