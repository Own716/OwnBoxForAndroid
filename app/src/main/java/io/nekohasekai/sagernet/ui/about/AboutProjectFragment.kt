package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.os.Bundle
import android.view.View
import com.danielstone.materialaboutlibrary.MaterialAboutFragment
import com.danielstone.materialaboutlibrary.items.MaterialAboutActionItem
import com.danielstone.materialaboutlibrary.model.MaterialAboutCard
import com.danielstone.materialaboutlibrary.model.MaterialAboutList
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.launchCustomTab
import io.nekohasekai.sagernet.ui.AboutFragment

class AboutProjectFragment : MaterialAboutFragment() {

    override fun getMaterialAboutList(activityContext: Context): MaterialAboutList {
        return MaterialAboutList.Builder()
            .addCard(
                MaterialAboutCard.Builder()
                    .outline(true)
                    .title(R.string.project)
                    .addItem(
                        MaterialAboutActionItem.Builder()
                            .icon(R.drawable.ic_baseline_sanitizer_24)
                            .text(R.string.github)
                            .setOnClickAction {
                                requireContext().launchCustomTab(
                                    "https://github.com/Own716/OwnBoxForAndroid"
                                )
                            }
                            .build()
                    )
                    .addItem(
                        MaterialAboutActionItem.Builder()
                            .icon(R.drawable.ic_qu_shadowsocks_foreground)
                            .text(R.string.telegram)
                            .setOnClickAction {
                                requireContext().launchCustomTab(
                                    "https://t.me/OwnBoxs"
                                )
                            }
                            .build()
                    )
                    .build()
            )
            .build()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        AboutFragment.applyOwnBoxAboutCardListStyle(this, view)
    }

}
