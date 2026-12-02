// What the timeline remembers while the app is running: its filters, the way it is viewed and
// where it was scrolled to. The page itself is unmounted whenever another page opens, so this
// lives outside it. It is deliberately not written to disk: a restart starts from a clean timeline.
const defaults = () => ({
  query: '',
  filterSections: [],
  sortDesc: true,
  dateFrom: '',
  dateTo: '',
  onlyFavorites: false,
  viewMode: 'list',
  scrollTop: 0,
  visibleCount: 0
})

let memory = defaults()

export const readTimelineMemory = () => memory

export function rememberTimeline(patch) {
  memory = { ...memory, ...patch }
}

export function resetTimelineMemory() {
  memory = defaults()
}
