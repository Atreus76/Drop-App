import { api, h, say } from './lib.js';

// Everything here comes from review-service. If it is down, the pages work without it: nothing waits for it.

/** For example "★ 4.6 (12)", or "New" before the first review. */
export function rating(average, count) {
  if (!count) return h('span', { class: 'quiet rating' }, 'New');
  return h('span', { class: 'rating' }, h('span', { 'aria-hidden': 'true' }, `★ ${average.toFixed(1)} (${count})`),
    h('span', { class: 'unseen' }, `Rated ${average.toFixed(1)} out of 5 by ${count} ${count === 1 ? 'customer' : 'customers'}`));
}

/** Fills in the ratings when they arrive. */
export async function showRatings(places) {
  const ratings = await api('GET', '/ratings').catch(() => null);
  if (!ratings) return;
  const known = new Map(ratings.map((r) => [r.restaurantId, r]));
  for (const [id, place] of places) place.replaceChildren(rating(known.get(id)?.average, known.get(id)?.count));
}

/** The section on the page of a restaurant. */
export function reviewsOf(restaurantId) {
  const section = h('section', { class: 'stack', 'aria-label': 'Reviews' });
  api('GET', `/reviews?restaurantId=${restaurantId}`).then(({ average, count, reviews }) => {
    section.replaceChildren(
      h('div', { class: 'row' }, h('h2', {}, 'What customers say'), rating(average, count)),
      ...(count === 0 ? [h('p', { class: 'quiet' }, 'No reviews yet. After a delivery you can write the first one.')]
        : reviews.map((r) => h('article', { class: 'panel review' },
            h('div', { class: 'row' }, h('strong', {}, r.author), h('span', { class: 'quiet' }, new Date(r.writtenAt).toLocaleDateString())),
            stars(r.stars), r.text && h('p', {}, r.text)))));
  }).catch(() => section.replaceChildren(h('p', { class: 'quiet' }, 'The reviews aren’t available right now.')));
  return section;
}

const stars = (n) => h('div', { class: 'stars', role: 'img', 'aria-label': `${n} out of 5` }, '★'.repeat(n), h('span', {}, '★'.repeat(5 - n)));

/** On the page of a delivered order. */
export function reviewForm(orderId, gone) {
  const box = h('div');
  const path = `/reviews/orders/${orderId}`;
  let tries = 0;

  async function load() {
    if (gone()) return;
    try {
      draw(await api('GET', path));
    } catch (e) {
      // review-service hears of the delivery a moment after we do.
      if (++tries < 10) setTimeout(load, e.status === 404 ? 1000 : 5000);
    }
  }

  function draw(mine) {
    const choices = [1, 2, 3, 4, 5].map((n) => h('input', { type: 'radio', name: 'stars', id: `stars-${n}`, value: n, checked: n === mine.stars }));
    const text = h('textarea', { id: 'review-text', maxlength: 1000, rows: 3 });
    text.value = mine.text ?? '';
    const button = h('button', { class: 'dark' }, mine.stars ? 'Change my review' : 'Send my review');
    box.replaceChildren(h('form', { class: 'panel stack', onsubmit: async (event) => {
      event.preventDefault();
      const chosen = choices.find((c) => c.checked);
      if (!chosen) {
        say('Please choose from 1 to 5 stars.');
        return;
      }
      button.disabled = true;
      try {
        draw(await api('PUT', path, { stars: Number(chosen.value), text: text.value }));
        say('Thank you! Your review is on the restaurant’s page.');
      } catch (e) {
        say(e.message);
        button.disabled = false;
      }
    } },
      h('fieldset', { class: 'choose' }, h('legend', {}, 'How was it?'),
        choices.map((c, i) => [c, h('label', { for: c.id }, h('span', { 'aria-hidden': 'true' }, '★'), h('span', { class: 'unseen' }, i === 0 ? '1 star' : `${i + 1} stars`))]).flat()),
      h('label', { for: 'review-text' }, 'What should others know? (optional)'), text,
      h('p', { class: 'quiet' }, 'Your first name is shown with it.'), button));
  }

  load();
  return box;
}
