import { useLayoutEffect, useRef, useState } from 'react'
import { Check } from 'lucide-react'
import { formatDate } from '@alinha/plugin-sdk'
import { cn } from '@alinha/ui'
import { STATUS_OPTIONS, type RoadmapAction } from '../roadmap'
import { pathThrough, progressPercent, type Pt } from '../roadmapPath'

/** Deadlines closer than this get a label under their circle. */
const SOON_DAYS = 30
const DAY_MS = 86_400_000

interface Line { w: number; h: number; points: Pt[] }

const statusLabel = (a: RoadmapAction) => STATUS_OPTIONS.find((o) => o.value === (a.status ?? 'todo'))?.label ?? ''

/** Days until the deadline, from midnight to midnight; null with no deadline. */
function daysLeft(a: RoadmapAction, today: Date): number | null {
  if (!a.dueOn) return null
  const midnight = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate())
  return Math.round((Date.parse(a.dueOn) - midnight) / DAY_MS)
}

function urgency(a: RoadmapAction, today: Date): string | null {
  if (a.status === 'done') return 'Feita'
  const d = daysLeft(a, today)
  if (d === null || d > SOON_DAYS) return null
  if (d < 0) return 'Em atraso'
  if (d === 0) return 'Termina hoje'
  return d === 1 ? 'Termina amanhã' : `Termina em ${d} dias`
}

/**
 * Where the plan stands: one circle per action, in the order on screen, each jumping to its row. Under a circle goes what
 * the list does not show at a glance: a close deadline, and whether it has passed.
 */
export function RoadmapMap({ actions, today = new Date() }: { actions: readonly RoadmapAction[]; today?: Date }) {
  const wrap = useRef<HTMLDivElement>(null)
  const grid = useRef<HTMLOListElement>(null)
  // The grid places the circles (breakpoints, stagger, labels); the line just follows their real centres.
  const [line, setLine] = useState<Line | null>(null)

  useLayoutEffect(() => {
    const box = wrap.current
    const list = grid.current
    if (!box || !list) return
    const measure = () => {
      const frame = box.getBoundingClientRect()
      setLine({
        w: frame.width,
        h: frame.height,
        points: [...list.children].map((li) => {
          const circle = (li.firstElementChild as HTMLElement).firstElementChild as HTMLElement
          const rect = circle.getBoundingClientRect()
          return { x: rect.left + rect.width / 2 - frame.left, y: rect.top + rect.height / 2 - frame.top }
        }),
      })
    }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const resize = new ResizeObserver(measure)
    resize.observe(list)
    return () => resize.disconnect()
  }, [actions.length])

  const jumpTo = (id: string) => {
    const row = document.getElementById(`acao-${id}`)
    if (!row) return
    row.scrollIntoView?.({ block: 'start' })
    row.focus({ preventScroll: true })
  }
  const d = pathThrough(line?.points ?? [])
  const solid = progressPercent(actions)

  // With every action still to start and no deadline close, the circles would only repeat the list's numbers.
  if (actions.every((a) => (a.status ?? 'todo') === 'todo' && !urgency(a, today))) return null
  return (
    <div className="hidden rounded-[16px] border border-line-soft bg-paper px-5 py-5 md:block">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-x-4 gap-y-1 text-xs text-ink-soft">
        <p>Por ordem de prioridade. Por baixo, as que terminam nos próximos {SOON_DAYS} dias.</p>
        <p className="flex flex-wrap items-center gap-x-4 gap-y-1">
          <span className="flex items-center gap-1.5"><span aria-hidden className="size-2.5 rounded-full bg-brand" />Feita</span>
          <span className="flex items-center gap-1.5"><span aria-hidden className="size-2.5 rounded-full border-2 border-dashed border-brand" />Em curso</span>
          <span className="flex items-center gap-1.5"><span aria-hidden className="size-2.5 rounded-full border-2 border-line" />Por fazer</span>
        </p>
      </div>
      {/* The hover scale rises above the circles, so the scroll container needs a little room or it clips the top row. */}
      <div className="overflow-x-auto pt-1">
        <div ref={wrap} className="relative w-max min-w-full">
          {line && (
            <svg aria-hidden viewBox={`0 0 ${line.w} ${line.h}`} className="absolute inset-0 size-full">
              <path d={d} fill="none" className="stroke-line-soft" strokeWidth={2} strokeDasharray="5 5" vectorEffect="non-scaling-stroke" />
              {solid > 0 && <path d={d} pathLength={100} strokeDasharray={`${solid} 100`} fill="none" className="stroke-brand" strokeWidth={2} vectorEffect="non-scaling-stroke" />}
            </svg>
          )}
          <ol ref={grid} aria-label="Progresso do plano" className="relative grid auto-cols-fr grid-flow-col">
            {actions.map((a, i) => {
              const late = urgency(a, today) === 'Em atraso'
              const note = urgency(a, today)
              return (
                <li key={a.id} className={cn('flex justify-center', i % 2 === 1 && 'md:pt-8')}>
                  <button type="button" onClick={() => jumpTo(a.id)} title={a.title} className="group flex flex-col items-center gap-1.5"
                    aria-label={`${i + 1}. ${a.title}. ${statusLabel(a)}${a.dueOn ? `, prazo ${formatDate(a.dueOn)}${late ? ', em atraso' : ''}` : ''}.`}>
                    <span className={cn(
                      'grid size-12 place-items-center rounded-full border-2 text-sm font-extrabold transition-transform group-hover:scale-110 md:size-14',
                      a.status === 'done' ? 'border-brand bg-brand text-white' : a.status === 'in-progress' ? 'border-dashed border-brand bg-paper text-brand' : 'border-line bg-paper text-ink-soft',
                    )}>
                      {a.status === 'done' ? <Check className="size-6" strokeWidth={3} aria-hidden /> : i + 1}
                    </span>
                    {note && <span className={cn('hidden max-w-[12ch] text-center text-xs leading-tight tabular-nums md:block', late ? 'font-bold text-risk-high-ink' : 'text-ink-soft')}>{note}</span>}
                  </button>
                </li>
              )
            })}
          </ol>
        </div>
      </div>
    </div>
  )
}
