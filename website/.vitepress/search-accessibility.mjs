// Accessibility fixes for the pinned VitePress 1.6.4 navigation, home and search templates.
// Fix the template before Vue compiles it, retaining the stock search and focus trap.
// Recheck these workarounds when updating VitePress.
export const searchAccessibility = {
  name: 'spancase-search-accessibility',
  enforce: 'pre',
  transform(source, id) {
    // Check each edit separately so a partial upstream change cannot silently skip a fix.
    function replace(pattern, replacement, expected = 1) {
      const count = typeof pattern === 'string'
        ? source.split(pattern).length - 1
        : source.match(pattern)?.length ?? 0
      if (count !== expected) {
        throw new Error(`Review VitePress accessibility in ${id}: expected ${expected} match(es) for ${pattern}, found ${count}`)
      }
      source = source.replaceAll(pattern, replacement)
    }

    if (id.endsWith('/theme-default/components/VPHome.vue')) {
      replace('class="VPHome"', 'class="VPHome" role="main"')
      return source
    }
    if (id.endsWith('/theme-default/components/VPNav.vue')) {
      // The full-screen menu otherwise stays open above the next tab stop.
      replace('class="VPNav"', `class="VPNav"
        @keydown.esc="if (isScreenOpen) { closeScreen(); $event.currentTarget.querySelector('[aria-controls=VPNavScreen]').focus() }"
        @focusout="isScreenOpen && $event.relatedTarget && !$event.currentTarget.contains($event.relatedTarget) && closeScreen()"`)
      return source
    }
    if (id.endsWith('/theme-default/components/VPNavBarSearchButton.vue')) {
      // Use the visible label and shortcut on desktop, with a title for the icon-only mobile button.
      replace(':aria-label=', 'aria-keyshortcuts="Control+k Meta+k /" :title=')
      return source
    }
    if (!id.endsWith('/theme-default/components/VPLocalSearchBox.vue')) return

    // Let the trap remember the opener before focusing the search field.
    replace(/onMounted\(\(\) => \{\s*focusSearchInput\(\)\s*\}\)/g, '')
    replace('useFocusTrap(el, {', "useFocusTrap(el, { initialFocus: '#localsearch-input', delayInitialFocus: false,")
    replace(/role="button"\s+:aria-owns="[^"]+"\s+aria-expanded="true"\s+aria-haspopup="listbox"/g,
      'role="dialog" aria-modal="true"')
    replace('</label>', '<span class="visually-hidden">{{ buttonText }}</span></label>')
    // VitePress handles Enter on submit buttons as a request to open the selected result.
    replace('class="back-button"', 'type="button" class="back-button"')

    // Make each link the option referenced by the search input. Use its visible title as the name.
    replace(/(:id="'localsearch-item-[^"]+"\s+:aria-selected="[^"]+"\s+role="option")\s*>\s*<a\s/g,
      'role="presentation"><a $1 tabindex="-1" ')
    replace(/:aria-label="\[\.\.\.p\.titles,[^"]+"/g, '')
    replace('class="title-icon"', 'class="title-icon" aria-hidden="true"')
    replace('<kbd :aria-label=', '<kbd role="img" :aria-label=', 4)
    replace('class="no-results"', 'class="no-results" aria-live="polite"')
    return source
  }
}
