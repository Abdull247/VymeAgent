package vyme.ai.agent.di

import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import vyme.ai.agent.feature.settings.data.repository.AIProviderRepositoryImpl
import vyme.ai.agent.feature.credentials.domain.repository.CredentialRepository
import vyme.ai.agent.feature.credentials.data.repository.FileCredentialRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindAIProviderRepository(
        aiProviderRepositoryImpl: AIProviderRepositoryImpl
    ): AIProviderRepository

    @Binds
    @Singleton
    abstract fun bindCredentialRepository(
        fileCredentialRepository: FileCredentialRepository
    ): CredentialRepository
}
