import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router-dom'
import { PRODUCT_NAME } from './brand'
import AppRoutes from './routes'
import { applyTheme, readTheme } from './theme'
import './theme.css'
import './index.css'

// Before the first render, so the page never shows in the wrong theme.
applyTheme(readTheme())

// index.html carries the same title for the moment before this runs (pinned by pathNaming.test.ts).
document.title = PRODUCT_NAME

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      <AppRoutes />
    </BrowserRouter>
  </StrictMode>,
)
