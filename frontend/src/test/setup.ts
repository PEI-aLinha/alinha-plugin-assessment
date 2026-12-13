import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterEach } from 'vitest'

// Without vitest globals, Testing Library cannot unmount between tests by itself.
afterEach(cleanup)

// findBy*/waitFor give up after 1 s by default, which a CI run with the whole workspace's tests in parallel exceeds on
// the first (cold-import) render. Passing queries return at once, so a longer ceiling only costs time on real failures.
configure({ asyncUtilTimeout: 10_000 })

// jsdom has no layout: Radix Select (the analyst picker, as#4) scrolls the chosen option into view and checks pointer
// capture. Same stubs as the risk-assets plugin.
Element.prototype.scrollIntoView ??= function scrollIntoView() {}
Element.prototype.hasPointerCapture ??= () => false
Element.prototype.releasePointerCapture ??= () => {}
