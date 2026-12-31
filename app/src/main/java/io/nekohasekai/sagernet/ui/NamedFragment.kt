package io.nekohasekai.sagernet.ui

import androidx.fragment.app.Fragment

abstract class NamedFragment : Fragment {

    constructor() : super()
    constructor(contentLayoutId: Int) : super(contentLayoutId)

    @get:androidx.annotation.StringRes
    abstract val nameRes: Int

}