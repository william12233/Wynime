package com.wynime.app.ui.mature

import com.wynime.app.platform.Context
import kotlinx.coroutines.Job

/** 在使用者發起操作時啟動平台背景工作。 */
internal expect fun supportTransfer(context: Context, job: Job)
