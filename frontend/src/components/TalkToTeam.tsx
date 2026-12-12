import { MessageCircle } from 'lucide-react'
import { Link } from 'react-router'
import { useHost } from '@alinha/plugin-sdk'
import { buttonClass } from '@alinha/ui'

/** «Falar com a equipa»: opens the assistant chat of the client's organization, where the team can be asked for. */
export function TalkToTeam() {
  const { organization, can } = useHost()
  // Without an organization, or without the right to write in the assistant, the link would lead to a closed door.
  if (!organization || !can('conversation', 'write')) return null
  return (
    <Link to={`/org/${organization.slug}/assistant`} className={buttonClass({ variant: 'secondary' })}>
      <MessageCircle className="size-4" aria-hidden />
      Falar com a equipa
    </Link>
  )
}
