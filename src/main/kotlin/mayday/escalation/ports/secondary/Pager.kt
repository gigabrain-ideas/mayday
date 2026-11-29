package mayday.escalation.ports.secondary

import mayday.escalation.domain.model.PageNotice

/** Port that delivers a page to people (webhook, SMS, push, chat). */
fun interface Pager {
    suspend fun page(notice: PageNotice)
}
