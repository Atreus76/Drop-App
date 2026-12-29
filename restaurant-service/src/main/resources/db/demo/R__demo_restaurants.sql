-- Runs again only when this file changes, and never overwrites a menu that someone edited.
INSERT INTO restaurant (id, owner_id, name, description) VALUES
    ('11111111-1111-1111-1111-111111111111', '00000000-0000-0000-0000-000000000011', 'Bếp Cô Hạnh', 'Northern Vietnamese home cooking.'),
    ('22222222-2222-2222-2222-222222222222', '00000000-0000-0000-0000-000000000012', 'Bánh Mì Sơn', 'Bánh mì, baked on the hour.')
ON CONFLICT DO NOTHING;
UPDATE restaurant SET lat = 21.0245, lng = 105.8570 WHERE id = '11111111-1111-1111-1111-111111111111';
UPDATE restaurant SET lat = 21.0362, lng = 105.8480 WHERE id = '22222222-2222-2222-2222-222222222222';

INSERT INTO menu_item (id, restaurant_id, name, description, price, available, created_at) VALUES
    ('11111111-0000-0000-0000-000000000001', '11111111-1111-1111-1111-111111111111', 'Phở bò tái', 'Beef noodle soup with rare slices', 65000, true, '2026-01-01 00:00:01Z'),
    ('11111111-0000-0000-0000-000000000002', '11111111-1111-1111-1111-111111111111', 'Nem rán', 'Three fried spring rolls, chilli dip', 45000, true, '2026-01-01 00:00:02Z'),
    ('11111111-0000-0000-0000-000000000003', '11111111-1111-1111-1111-111111111111', 'Bún chả', 'Grilled pork, rice noodles, herbs', 60000, true, '2026-01-01 00:00:03Z'),
    ('11111111-0000-0000-0000-000000000004', '11111111-1111-1111-1111-111111111111', 'Cơm thịt kho', 'Caramel pork and egg over rice', 55000, true, '2026-01-01 00:00:04Z'),
    ('11111111-0000-0000-0000-000000000005', '11111111-1111-1111-1111-111111111111', 'Rau muống xào tỏi', 'Morning glory fried with garlic', 35000, true, '2026-01-01 00:00:05Z'),
    ('11111111-0000-0000-0000-000000000006', '11111111-1111-1111-1111-111111111111', 'Cà phê sữa đá', 'Iced coffee with condensed milk', 30000, true, '2026-01-01 00:00:06Z'),
    ('22222222-0000-0000-0000-000000000001', '22222222-2222-2222-2222-222222222222', 'Bánh mì thịt', 'Pork, pâté, pickles and herbs', 30000, true, '2026-01-01 00:00:01Z'),
    ('22222222-0000-0000-0000-000000000002', '22222222-2222-2222-2222-222222222222', 'Bánh mì trứng', 'Two fried eggs, chilli, soy', 25000, true, '2026-01-01 00:00:02Z'),
    ('22222222-0000-0000-0000-000000000003', '22222222-2222-2222-2222-222222222222', 'Trà đá', 'Iced green tea', 5000, false, '2026-01-01 00:00:03Z')
ON CONFLICT DO NOTHING;
