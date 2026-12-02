import '@testing-library/jest-dom/vitest'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, test } from 'vitest'
import { NAME_REST, PRODUCT_NAME, SHORT_NAME } from '../brand'
import VaultScreen from '../vault/VaultScreen'
import Brand from './Brand'

afterEach(cleanup)

test('the brand is the logo and the full name, its second word in its own span', () => {
  const { container } = render(<Brand />)

  const name = screen.getByText(SHORT_NAME)
  expect(name).toHaveClass('brand-name')
  expect(name).toHaveTextContent(PRODUCT_NAME)
  expect(screen.getByText(NAME_REST)).toHaveClass('brand-name-rest')
  expect(container.querySelector('.brand .logo-mark')).toBeInTheDocument()
})

test('a vault screen (setup, unlock, login) shows the full name above its card', () => {
  render(
    <VaultScreen title="A title">
      <p>Body</p>
    </VaultScreen>,
  )

  expect(document.querySelector('.vault-brand .brand-name')).toHaveTextContent(PRODUCT_NAME)
  expect(screen.getByRole('heading', { level: 1, name: 'A title' })).toBeInTheDocument()
})
