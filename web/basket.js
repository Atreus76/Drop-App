// The basket stays in this browser tab, so it survives the trip to the login page.
const KEY = 'basket';
const EMPTY = { restaurantId: null, restaurantName: '', lines: [] };

export const basket = {
  get: () => JSON.parse(sessionStorage.getItem(KEY)) ?? structuredClone(EMPTY),
  clear: () => sessionStorage.removeItem(KEY),
  food: () => basket.get().lines.reduce((sum, l) => sum + l.price * l.quantity, 0),

  change(restaurant, item, by) {
    // An order has one restaurant: choosing from another one starts a new basket.
    let b = basket.get();
    if (b.restaurantId !== restaurant.id) b = { ...structuredClone(EMPTY), restaurantId: restaurant.id, restaurantName: restaurant.name };
    let line = b.lines.find((l) => l.id === item.id);
    if (!line) b.lines.push(line = { id: item.id, name: item.name, price: item.price, quantity: 0 });
    line.quantity = Math.min(99, line.quantity + by);
    b.lines = b.lines.filter((l) => l.quantity > 0);
    b.key = crypto.randomUUID(); // sent with the order, so that trying again never orders twice
    sessionStorage.setItem(KEY, JSON.stringify(b));
  },

  /** Takes over new prices and drops dishes that are gone. Returns true if anything changed. */
  match(menu) {
    const b = basket.get();
    if (b.restaurantId !== menu.restaurant.id) return false;
    const before = JSON.stringify(b);
    b.lines = b.lines.flatMap((l) => {
      const item = menu.items.find((i) => i.id === l.id && i.available);
      return item ? [{ ...l, name: item.name, price: item.price }] : [];
    });
    sessionStorage.setItem(KEY, JSON.stringify(b));
    return JSON.stringify(b) !== before;
  },
};
