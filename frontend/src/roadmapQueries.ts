import { useApiMutation, useApiQuery } from '@alinha/plugin-sdk'
import { KEYS, type AssessmentSummary } from './api'
import { ROADMAP_KEY, ROADMAP_PATH, validatePath, type Roadmap } from './roadmap'

export function useRoadmap() {
  return useApiQuery<Roadmap>([...ROADMAP_KEY], ROADMAP_PATH)
}

/**
 * The consultant validates the results and the roadmap (assessment#8): the order shown is the one the client gets.
 * The body, when there is a message for the client, is `{ note }`.
 */
export function useValidateRoadmap(assessmentId: string) {
  return useApiMutation<{ note: string } | undefined, AssessmentSummary>({
    path: validatePath(assessmentId),
    invalidates: [[...ROADMAP_KEY], KEYS.list],
  })
}
