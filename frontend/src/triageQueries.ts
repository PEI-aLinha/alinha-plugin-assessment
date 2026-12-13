import { useApiQuery } from '@alinha/plugin-sdk'
import {
  assessmentTriagePath,
  ASSESSMENT_TRIAGE_KEY,
  roadmapTriagePath,
  ROADMAP_TRIAGE_KEY,
  type AssessmentTriage,
  type RoadmapTriage,
} from './triage'

/** The findings of the assessment under review (`assessment:review`, the consultant). */
export function useAssessmentTriage(assessmentId: string) {
  return useApiQuery<AssessmentTriage>(ASSESSMENT_TRIAGE_KEY(assessmentId), assessmentTriagePath(assessmentId))
}

/** The findings of the roadmap of [framework], once there is one to look at. */
export function useRoadmapTriage(framework: string | undefined) {
  return useApiQuery<RoadmapTriage>(ROADMAP_TRIAGE_KEY(framework ?? ''), roadmapTriagePath(framework ?? ''), { enabled: !!framework })
}
