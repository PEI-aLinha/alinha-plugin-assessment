import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { PluginHostContext, type PluginHost } from '@alinha/plugin-sdk'
import { TalkToTeam } from './TalkToTeam'

const view = (host: Partial<PluginHost>) => render(
  <MemoryRouter>
    <PluginHostContext.Provider value={{
      tenantId: 't', organization: { id: 't', slug: 'comp-agueda', name: 'C' }, user: { id: 'u', name: 'U', roles: [] },
      can: () => true, api: vi.fn() as unknown as PluginHost['api'], reauthenticate: vi.fn(), ...host,
    }}><TalkToTeam /></PluginHostContext.Provider>
  </MemoryRouter>,
)

describe('TalkToTeam', () => {
  it('links to the organization assistant', () => {
    view({})
    expect(screen.getByRole('link', { name: 'Falar com a equipa' })).toHaveAttribute('href', '/org/comp-agueda/assistant')
  })

  it('asks for the right to write in conversations', () => {
    const can = vi.fn(() => false)
    view({ can })
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
    expect(can).toHaveBeenCalledWith('conversation', 'write')
  })

  it('shows nothing without an organization', () => {
    view({ organization: undefined as unknown as PluginHost['organization'] })
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
  })
})
