import type { McpRefusalReason } from '../../api'

/** Where the access log lives: under Settings, since it has no tab of its own. */
export const MCP_LOG_PATH = '/settings/outside-clients'

/** The section's and the log's name, the same on both screens. */
export const MCP_TITLE = 'Outside AI clients (MCP)'

/** Said wherever a client's name is shown: it is the client's own word for itself (its `User-Agent`). */
export const AS_REPORTED = 'as reported by the client'

/** The phone listener: the MCP server and its settings answer this computer only (403 `local-only`). */
export const ONLY_HERE = 'Available only on this computer. Open Settings there to turn it on or off, or to see its log.'

export const REFUSAL_REASONS: Record<McpRefusalReason, string> = {
  WRONG_TOKEN: 'Wrong or missing token',
  NOT_LOCAL: 'Not from this computer',
  ORIGIN: 'From a web page',
  HOST: 'Addressed to another host name',
  LOCKED: 'The vault was locked',
  OFF: 'The server was off',
}

/** A client's name as shown; one that sent none is said so, never left blank. */
export function clientLabel(name: string | null): string {
  return name ?? 'No name sent'
}
