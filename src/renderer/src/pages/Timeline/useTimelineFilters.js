import { useEffect, useMemo, useState } from 'react'
import { readTimelineMemory, rememberTimeline } from './timelineMemory'

/**
 * The timeline's filters: text search, sections (empty = all), a date range, favourites only,
 * and the sort direction. They survive leaving the page (see timelineMemory.js).
 */
export function useTimelineFilters() {
  const [query, setQuery] = useState(() => readTimelineMemory().query)
  const [filterSections, setFilterSections] = useState(() => readTimelineMemory().filterSections)
  const [sortDesc, setSortDesc] = useState(() => readTimelineMemory().sortDesc)
  const [dateFrom, setDateFrom] = useState(() => readTimelineMemory().dateFrom)
  const [dateTo, setDateTo] = useState(() => readTimelineMemory().dateTo)
  const [onlyFavorites, setOnlyFavorites] = useState(() => readTimelineMemory().onlyFavorites)

  useEffect(() => {
    rememberTimeline({ query, filterSections, sortDesc, dateFrom, dateTo, onlyFavorites })
  }, [query, filterSections, sortDesc, dateFrom, dateTo, onlyFavorites])

  const hasActiveFilter = Boolean(query || filterSections.length > 0 || dateFrom || dateTo || onlyFavorites)

  const clearFilters = () => {
    setQuery('')
    setFilterSections([])
    setDateFrom('')
    setDateTo('')
    setOnlyFavorites(false)
  }

  const filters = useMemo(
    () => ({ filterSections, sortDesc, query, dateFrom, dateTo, onlyFavorites }),
    [filterSections, sortDesc, query, dateFrom, dateTo, onlyFavorites]
  )

  return {
    filters,
    query, setQuery,
    filterSections, setFilterSections,
    sortDesc, toggleSort: () => setSortDesc(value => !value),
    dateFrom, dateTo, setDateRange: (from, to) => { setDateFrom(from); setDateTo(to) },
    onlyFavorites, toggleOnlyFavorites: () => setOnlyFavorites(value => !value),
    hasActiveFilter,
    clearFilters
  }
}
