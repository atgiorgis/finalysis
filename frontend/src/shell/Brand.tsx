import { NAME_REST, SHORT_NAME } from '../brand'
import { LogoMark } from './icons'

/**
 * The logo and the product's name (step 10-7): "Finalysis" in bold and "Ledger" at regular weight, the same size. In
 * the top bar the second word shows only where the month picker sits in the bar's first row (index.css).
 */
export default function Brand({ className }: { className?: string }) {
  return (
    <span className={className ? `brand ${className}` : 'brand'}>
      <LogoMark />
      <span className="brand-name">
        {SHORT_NAME}
        <span className="brand-name-rest"> {NAME_REST}</span>
      </span>
    </span>
  )
}
