package com.pycher.di

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.pycher.PycherApplication
import com.pycher.ui.categories.CategoriesViewModel
import com.pycher.ui.multisend.MultisendViewModel
import com.pycher.ui.nft.NftViewModel
import com.pycher.ui.settings.SettingsViewModel
import com.pycher.ui.stats.StatisticsViewModel
import com.pycher.ui.update.UpdateViewModel
import com.pycher.ui.wallet.MintViewModel
import com.pycher.ui.wallet.WalletViewModel

/**
 * Factory that builds ViewModels from the [AppContainer]. Used as
 * `viewModel(factory = AppViewModelProvider.Factory)` in the Compose screens.
 */
object AppViewModelProvider {
    val Factory = viewModelFactory {
        initializer {
            val container = pycherApplication().container
            SettingsViewModel(container.settings, container.walletRepository, container.updateRepository)
        }
        initializer {
            val container = pycherApplication().container
            WalletViewModel(container.walletRepository, container.mintTaskStore, container.walletGroupStore)
        }
        initializer {
            val container = pycherApplication().container
            MintViewModel(container.walletRepository, container.mintTaskRunner, container.walletGroupStore)
        }
        initializer {
            val container = pycherApplication().container
            UpdateViewModel(container.updateRepository, container.apkInstaller)
        }
        initializer {
            StatisticsViewModel(pycherApplication().container.mintTaskStore)
        }
        initializer {
            val container = pycherApplication().container
            CategoriesViewModel(container.walletGroupStore, container.walletRepository)
        }
        initializer {
            val container = pycherApplication().container
            MultisendViewModel(container.walletRepository, container.mintTaskRunner, container.walletGroupStore, container.customTokenStore)
        }
        initializer {
            val container = pycherApplication().container
            NftViewModel(container.walletRepository, container.mintTaskStore, container.nftCacheStore, container.marketListingStore)
        }
    }
}

private fun CreationExtras.pycherApplication(): PycherApplication =
    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PycherApplication
