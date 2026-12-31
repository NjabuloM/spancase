// VitePress 1.6.4 nests a form in a button and links inside listbox options.
// Fix the template before Vue compiles it, retaining the stock search and focus trap.
// Recheck these workarounds when updating VitePress.
export const searchAccessibility = {
  name: 'spancase-search-accessibility',
  enforce: 'pre',
  transform(source, id) {
    if (id.endsWith('/theme-default/components/VPNavBarSearchButton.vue')) {
      // Use the visible label and shortcut on desktop, with a title for the icon-only mobile button.
      return source.replace(':aria-label=', 'aria-keyshortcuts="Control+k Meta+k /" :title=')
    }
    if (!id.endsWith('/theme-default/components/VPLocalSearchBox.vue')) return
    return source
      // Let the trap remember the opener before focusing the search field.
      .replace(/onMounted\(\(\) => \{\s*focusSearchInput\(\)\s*\}\)/, '')
      .replace('useFocusTrap(el, {', "useFocusTrap(el, { initialFocus: '#localsearch-input', delayInitialFocus: false,")
      .replace(/role="button"\s+:aria-owns="[^"]+"\s+aria-expanded="true"\s+aria-haspopup="listbox"/,
        'role="dialog" aria-modal="true"')
      .replace('</label>', '<span class="visually-hidden">{{ buttonText }}</span></label>')
      // Make each link the option referenced by the search input. Use its visible title as the name.
      .replace(/(:id="'localsearch-item-[^"]+"\s+:aria-selected="[^"]+"\s+role="option")\s*>\s*<a\s/,
        'role="presentation"><a $1 tabindex="-1" ')
      .replace(/:aria-label="\[\.\.\.p\.titles,[^"]+"/, '')
      .replace('class="title-icon"', 'class="title-icon" aria-hidden="true"')
      .replaceAll('<kbd :aria-label=', '<kbd role="img" :aria-label=')
      .replace('class="no-results"', 'class="no-results" aria-live="polite"')
  }
}
