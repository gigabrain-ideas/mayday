package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.PageNotice

/** Port that delivers a page to people (webhook, SMS, push, chat). */
fun interface Pager {
    suspend fun page(notice: PageNotice)
}
