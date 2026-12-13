/**
 * Why a measure is not met, in plain words: the Compliance Engine's reason, shown as it is (RNF05).
 */
import type { components } from '@alinha/api-client'
import { ANSWER_LABEL } from './questionnaire'

export type ControlReason = components['schemas']['ControlReason']

/** The providers the client may connect, by plugin id; any other is "verificação automática". */
const PROVIDER_LABEL: Record<string, string> = {
  'code-repository': 'repositório de código',
  'external-surface': 'análise do site e domínio',
}

/** "a verificação do site", as a sentence names the source of a suggestion. */
const PROVIDER_SOURCE: Record<string, string> = {
  'code-repository': 'verificação do repositório de código',
  'external-surface': 'verificação do site',
}

export const providerSource = (id: string) => PROVIDER_SOURCE[id] ?? 'verificação automática'

export const providerName = (id: string) => PROVIDER_LABEL[id] ?? 'verificação automática'

const ANSWERED: Record<Exclude<ControlReason, 'weak-evidence' | 'evidence-failed'>, string> = {
  'answered-no': ANSWER_LABEL.no,
  'answered-unknown': ANSWER_LABEL.unknown,
  'answered-partial': ANSWER_LABEL.partial,
}

export function reasonText(reason: ControlReason, providers: readonly string[] = []): string {
  if (reason === 'weak-evidence') return 'A resposta é «Sim», mas falta uma prova mais forte.'
  if (reason === 'evidence-failed') {
    const sources = [...new Set(providers.map(providerName))].join(', ')
    return sources
      ? `Uma verificação automática (${sources}) encontrou um problema.`
      : 'Uma verificação automática encontrou um problema.'
  }
  return `Respondeu «${ANSWERED[reason]}».`
}
