ALTER TABLE restaurant
    ADD COLUMN lat double precision NOT NULL DEFAULT 21.0285,  -- the city centre, until someone sets it
    ADD COLUMN lng double precision NOT NULL DEFAULT 105.8542;

ALTER TABLE ticket ADD COLUMN driver_name varchar(120);  -- who will collect the food
