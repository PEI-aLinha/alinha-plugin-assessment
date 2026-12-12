import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { TeamMessage } from './TeamMessage'

describe('TeamMessage', () => {
  it.each([null, undefined, ''])('shows nothing for %j', (note) => {
    const { container } = render(<TeamMessage note={note} />)
    expect(container).toBeEmptyDOMElement()
  })

  it('shows the note as plain text, keeping its lines', () => {
    render(<TeamMessage note={'Veja <b>isto</b>\nObrigado'} />)
    expect(screen.getByRole('heading', { name: 'Mensagem da equipa' })).toBeInTheDocument()
    const text = screen.getByText(/Veja <b>isto<\/b>/)
    expect(text.querySelector('b')).toBeNull()
    expect(text).toHaveClass('whitespace-pre-wrap')
  })
})
