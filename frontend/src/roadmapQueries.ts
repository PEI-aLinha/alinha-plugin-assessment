import { useApiMutation, useApiQuery } from '@alinha/plugin-sdk'
import { KEYS, type AssessmentSummary } from './api'
import { ROADMAP_KEY, ROADMAP_PATH, validatePath, type Roadmap } from './roadmap'

/** Every few seconds while the AI's order is pending, so it appears without a reload. */
const PENDING_REFETCH_MS = 5000

export function useRoadmap() {
  return useApiQuery<Roadmap>([...ROADMAP_KEY], ROADMAP_PATH, {
    refetchInterval: (query) => (query.state.data?.aiOrder?.status === 'pending' ? PENDING_REFETCH_MS : false),
  })
}

/** The consultant validates the results and the roadmap (assessment#8): the order shown is the one the client gets. */
export function useValidateRoadmap(assessmentId: string) {
  return useApiMutation<void, AssessmentSummary>({
    path: validatePath(assessmentId),
    invalidates: [[...ROADMAP_KEY], KEYS.list],
  })
}
