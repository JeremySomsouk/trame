const languages = document.querySelector('.languages');
const options = [...languages.querySelectorAll('a')];
const selected = options.find(a => a.hasAttribute('aria-current'));

// Only negotiate on first entry at the root. A language link always wins.
try {
  const preferred = localStorage.getItem('trame-language');
  const match = preferred
    ? options.find(a => a.lang === preferred)
    : navigator.languages.map(tag => tag.split('-')[0]).map(code => options.find(a => a.lang === code)).find(Boolean);
  if (location.pathname === '/' && !location.hash && match && match !== selected) {
    location.replace(match.pathname + location.search);
  }
  for (const option of options) {
    option.addEventListener('click', () => {
      try { localStorage.setItem('trame-language', option.lang); } catch {}
    });
  }
} catch { /* The HTML links work without storage. */ }

document.addEventListener('click', e => {
  if (!languages.contains(e.target)) languages.open = false;
});
document.addEventListener('keydown', e => {
  if (languages.open && e.key === 'Escape') {
    languages.open = false;
    languages.querySelector('summary').focus();
  }
});

const copy = document.querySelector('.address button');
if (navigator.clipboard?.writeText) {
  copy.hidden = false;
  copy.addEventListener('click', async () => {
    const status = document.querySelector('[role=status]');
    try {
      await navigator.clipboard.writeText(document.querySelector('#url').href);
      status.textContent = copy.dataset.ok;
    } catch {
      status.textContent = copy.dataset.error;
    }
  });
}
