/**
 * Where a citation was followed from (Phase 10 step 10-24, docs/plans/phase-10.md §30): the conversation and the turn
 * of the answer, as `?chat=<conversation id>-<turn>` on the page the citation opens. Two numbers and nothing else of
 * the chat: no question, no figure. It lives in the URL, so a reload keeps it and nothing is written to browser
 * storage (browserStorage.test.ts); a page's own filters keep it because they change the parameters they own and
 * leave the others, and the menu's links drop it because they carry only the month.
 */
export const ORIGIN_PARAM = 'chat'

export interface CitationOrigin {
  conversationId: string
  turn: string
}

/** The parameter's value for a turn of a conversation. */
export function originValue(conversationId: number, turn: number): string {
  return `${conversationId}-${turn}`
}

/** The origin a URL names, or null when it names none or anything but two numbers. */
export function parseOrigin(value: string | null): CitationOrigin | null {
  const match = value ? /^(\d{1,18})-(\d{1,9})$/.exec(value) : null
  return match ? { conversationId: match[1], turn: match[2] } : null
}

/** A citation's link, carrying the answer it is followed from; unchanged without one. */
export function withOrigin(href: string, origin: string | undefined): string {
  if (!origin) {
    return href
  }
  return `${href}${href.includes('?') ? '&' : '?'}${ORIGIN_PARAM}=${encodeURIComponent(origin)}`
}

/** The id of an answer on the chat page, which the way back scrolls to. */
export function answerAnchor(origin: string): string {
  return `answer-${origin}`
}

/** The way back: the conversation, at that answer. Built from the two parsed numbers only. */
export function conversationHref(origin: CitationOrigin): string {
  return `/chat/${origin.conversationId}#${answerAnchor(`${origin.conversationId}-${origin.turn}`)}`
}
