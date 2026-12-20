'use strict';

const searchForm = document.getElementById('guide-search');
const searchBox = document.getElementById('find-guide');
const countLabel = document.getElementById('result-count');
const empty = document.getElementById('no-results');
const reset = document.getElementById('clear-search');
const printButton = document.getElementById('print-guide');
const chapters = Array.from(document.querySelectorAll('#chapters section'));
const tocLinks = Array.from(document.querySelectorAll('.toc nav a'));
const helpTitles = Array.from(document.querySelectorAll('.faq details'));
const numerals = new Intl.NumberFormat('ar-EG');
let closedBeforePrint = [];
const simplify = (value) => value.toLowerCase().normalize('NFKC')
  .replace(/[\u064B-\u065F\u0670\u0640]/g, '')
  .replace(/[أإآٱ]/g, 'ا').replace(/ى/g, 'ي').replace(/ة/g, 'ه')
  .replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
const indexed = chapters.map(chapter => ({
  chapter, terms:simplify(chapter.textContent +' '+ (chapter.dataset.search || ''))
}));
function filter() {
  const query = simplify(searchBox.value);
  const words = query.split(' ').filter(Boolean);
  let visible = 0;
  for (const {chapter,terms} of indexed) {
    chapter.hidden = !words.every(word => terms.includes(word));
    if (!chapter.hidden) visible++;
  }
  reset.hidden = !searchBox.value;
  empty.hidden = visible !== 0;
  countLabel.textContent = searchBox.value.trim() ? 'الفصول المطابقة: '+numerals.format(visible) : '';
}
function showAll() {
  searchBox.value = '';
  filter();
}
function revealLink() {
  const target = chapters.find(chapter => '#'+chapter.id === location.hash);
  if (target?.hidden) {
    showAll();
    target.scrollIntoView({block:'start',behavior:'instant'});
  }
}
searchForm.addEventListener('submit',event => {
  event.preventDefault();
  filter();
  const match = chapters.find(chapter => !chapter.hidden);
  if (searchBox.value.trim() && match) match.focus();
});
searchBox.addEventListener('input',filter);
searchForm.addEventListener('reset',event => {
  event.preventDefault();
  showAll();
  searchBox.focus();
});
for (const link of tocLinks) link.addEventListener('click',() => {
  const chapter = chapters.find(item => '#'+item.id === link.hash);
  if (chapter?.hidden) showAll();
});
window.addEventListener('hashchange',revealLink);
window.addEventListener('beforeprint', () => {
  closedBeforePrint = helpTitles.filter(panel => !panel.open);
  closedBeforePrint.forEach(panel => { panel.open = true; });
});
window.addEventListener('afterprint', () => {
  closedBeforePrint.forEach(panel => { panel.open = false; });
  closedBeforePrint = [];
});
printButton.addEventListener('click',() => window.print());
searchForm.hidden = false;
printButton.hidden = false;
revealLink();
