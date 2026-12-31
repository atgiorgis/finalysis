import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { ORIGIN_PARAM, conversationHref, parseOrigin } from '../citationOrigin'

/**
 * "← Back to conversation", above the title of a page a chat citation opened (Phase 10 step 10-24). It shows while the
 * URL names the answer the citation was in (`?chat=`, citationOrigin.ts), on every page but the chat itself, so each
 * citation target has it without knowing about it. An ordinary link: the browser's back button is untouched.
 */
export default function BackToConversation() {
  const { pathname } = useLocation()
  const [params] = useSearchParams()
  const origin = parseOrigin(params.get(ORIGIN_PARAM))
  if (!origin || pathname === '/chat' || pathname.startsWith('/chat/')) {
    return null
  }
  return (
    <nav aria-label="Back" className="back-to-conversation">
      <Link to={conversationHref(origin)}>
        <span aria-hidden="true">←</span> Back to conversation
      </Link>
    </nav>
  )
}
