package et.alpha.meret.core.data.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import et.alpha.meret.core.data.measure.BoundaryWalkRepository
import et.alpha.meret.core.data.measure.DataStoreTimadSize
import et.alpha.meret.core.data.measure.MeasureRingDraftRepository
import et.alpha.meret.core.data.measure.MeasurementRepository
import et.alpha.meret.core.data.measure.PlotRepository
import et.alpha.meret.core.data.measure.TimadSize
import et.alpha.meret.core.data.tracking.ProcessedFixListener
import et.alpha.meret.domain.measure.BoundaryWalk
import et.alpha.meret.domain.measure.MeasureRingDraft
import et.alpha.meret.domain.measure.MeasurementStore
import et.alpha.meret.domain.measure.SaveMeasurementUseCase
import et.alpha.meret.domain.measure.WalkBoundary
import et.alpha.meret.domain.tracking.RecordingCommands
import et.alpha.meret.domain.tracking.StartTrackingUseCase

@Module
@InstallIn(SingletonComponent::class)
public abstract class MeasurementModule {
    @Binds
    public abstract fun bindMeasurementStore(repository: MeasurementRepository): MeasurementStore

    @Binds
    public abstract fun bindPlotRepository(repository: MeasurementRepository): PlotRepository

    @Binds
    public abstract fun bindTimadSize(timadSize: DataStoreTimadSize): TimadSize

    @Binds
    public abstract fun bindMeasureRingDraft(
        repository: MeasureRingDraftRepository,
    ): MeasureRingDraft

    @Binds
    public abstract fun bindBoundaryWalk(repository: BoundaryWalkRepository): BoundaryWalk

    /** The same instance as [bindBoundaryWalk]'s: the recording feeds the walk on screen. */
    @Binds
    public abstract fun bindProcessedFixListener(
        repository: BoundaryWalkRepository,
    ): ProcessedFixListener

    public companion object {
        /** `:domain` has no `@Inject`. */
        @Provides
        public fun provideSaveMeasurementUseCase(store: MeasurementStore): SaveMeasurementUseCase =
            SaveMeasurementUseCase(store)

        /** `:domain` has no `@Inject`. */
        @Provides
        public fun provideWalkBoundary(
            walk: BoundaryWalk,
            startTracking: StartTrackingUseCase,
            commands: RecordingCommands,
        ): WalkBoundary = WalkBoundary(walk, startTracking, commands)
    }
}
