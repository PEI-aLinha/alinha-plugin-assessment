import '@testing-library/jest-dom/vitest'
import { cleanup } from '@testing-library/react'
import { afterEach } from 'vitest'

// Without vitest globals, Testing Library cannot unmount between tests by itself.
afterEach(cleanup)

// jsdom has no layout: Radix Select (the analyst picker, as#4) scrolls the chosen option into view and checks pointer
// capture. Same stubs as the risk-assets plugin.
Element.prototype.scrollIntoView ??= function scrollIntoView() {}
Element.prototype.hasPointerCapture ??= () => false
Element.prototype.releasePointerCapture ??= () => {}
