-- Add stable category IDs and preserve administrator-managed rows on name conflicts.
INSERT INTO service_categories (id, parent_id, name_en, name_am, description, description_am, active, created_at, updated_at)
VALUES
('10000000-0000-4000-8000-000000000010', NULL, 'Moving and Packing', 'የቤት ዕቃ ማጓጓዝና ማሸግ',
    'Packing, loading, and local moves for homes and small offices.', 'ለቤትና ለአነስተኛ ቢሮዎች ዕቃ ማሸግ፣ መጫን እና ማጓጓዝ።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000011', NULL, 'Metalwork and Welding', 'የብረት ሥራና ብየዳ',
    'Fabrication and repair of metal gates, grilles, and railings.', 'የብረት በሮች፣ የመስኮት መከላከያዎች እና አጥሮች ማምረትና መጠገን።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000012', NULL, 'Tile Installation and Repair', 'የሰድር ንጣፍና ጥገና',
    'Floor and wall tile installation, replacement, and grout repair.', 'የወለልና የግድግዳ ሰድር ማንጠፍ፣ መቀየር እና የሰድር መገጣጠሚያ ጥገና።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000013', NULL, 'Home Technology', 'የቤት ቴክኖሎጂ',
    'Setup of home Wi-Fi, televisions, satellite dishes, and security cameras.', 'የቤት ዋይፋይ፣ ቴሌቪዥን፣ የሳተላይት ዲሽ እና የደኅንነት ካሜራዎች መግጠምና ማዋቀር።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000014', NULL, 'Gardening and Yard Care', 'የአትክልትና የግቢ እንክብካቤ',
    'Planting, lawn and hedge maintenance, and yard cleanup.', 'ተክል መትከል፣ የሣርና የአጥር ተክሎች እንክብካቤ እና ግቢ ማጽዳት።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000015', NULL, 'Pest Control', 'የተባይ ቁጥጥር',
    'Professional pest inspection and treatment for homes and small offices.', 'በቤትና በአነስተኛ ቢሮዎች የተባይ ፍተሻና ቁጥጥር አገልግሎት።', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT DO NOTHING;

INSERT INTO service_categories (id, parent_id, name_en, name_am, active, created_at, updated_at)
SELECT seed.id::uuid, parent.id, seed.name_en, seed.name_am, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM (VALUES
    ('11000000-0000-4000-8000-000000000025', '10000000-0000-4000-8000-000000000009', 'Tutoring', 'School Subject Tutoring', 'የትምህርት ዘርፎች የግል ትምህርት'),
    ('11000000-0000-4000-8000-000000000026', '10000000-0000-4000-8000-000000000009', 'Tutoring', 'Language Tutoring', 'የቋንቋ ትምህርት'),
    ('11000000-0000-4000-8000-000000000027', '10000000-0000-4000-8000-000000000009', 'Tutoring', 'Exam Preparation', 'የፈተና ዝግጅት'),
    ('11000000-0000-4000-8000-000000000028', '10000000-0000-4000-8000-000000000010', 'Moving and Packing', 'Home Moving', 'የቤት ዕቃ ዝውውር'),
    ('11000000-0000-4000-8000-000000000029', '10000000-0000-4000-8000-000000000010', 'Moving and Packing', 'Office Moving', 'የቢሮ ዕቃ ዝውውር'),
    ('11000000-0000-4000-8000-000000000030', '10000000-0000-4000-8000-000000000010', 'Moving and Packing', 'Packing and Unpacking', 'ዕቃ ማሸግና መፍታት'),
    ('11000000-0000-4000-8000-000000000031', '10000000-0000-4000-8000-000000000011', 'Metalwork and Welding', 'Metal Gate Fabrication and Repair', 'የብረት በር ማምረትና ጥገና'),
    ('11000000-0000-4000-8000-000000000032', '10000000-0000-4000-8000-000000000011', 'Metalwork and Welding', 'Metal Railings and Grilles', 'የብረት አጥርና የመስኮት መከላከያ'),
    ('11000000-0000-4000-8000-000000000033', '10000000-0000-4000-8000-000000000011', 'Metalwork and Welding', 'Welding Repairs', 'የብየዳ ጥገና'),
    ('11000000-0000-4000-8000-000000000034', '10000000-0000-4000-8000-000000000012', 'Tile Installation and Repair', 'Floor Tiling', 'የወለል ሰድር ንጣፍ'),
    ('11000000-0000-4000-8000-000000000035', '10000000-0000-4000-8000-000000000012', 'Tile Installation and Repair', 'Wall Tiling', 'የግድግዳ ሰድር ንጣፍ'),
    ('11000000-0000-4000-8000-000000000036', '10000000-0000-4000-8000-000000000012', 'Tile Installation and Repair', 'Tile and Grout Repair', 'የሰድርና የመገጣጠሚያ ጥገና'),
    ('11000000-0000-4000-8000-000000000037', '10000000-0000-4000-8000-000000000013', 'Home Technology', 'Home Wi-Fi Setup', 'የቤት ዋይፋይ ማዋቀር'),
    ('11000000-0000-4000-8000-000000000038', '10000000-0000-4000-8000-000000000013', 'Home Technology', 'TV and Satellite Dish Setup', 'ቴሌቪዥንና የሳተላይት ዲሽ መግጠም'),
    ('11000000-0000-4000-8000-000000000039', '10000000-0000-4000-8000-000000000013', 'Home Technology', 'Security Camera Installation', 'የደኅንነት ካሜራ ተከላ'),
    ('11000000-0000-4000-8000-000000000040', '10000000-0000-4000-8000-000000000014', 'Gardening and Yard Care', 'Planting and Garden Maintenance', 'ተክል መትከልና የአትክልት እንክብካቤ'),
    ('11000000-0000-4000-8000-000000000041', '10000000-0000-4000-8000-000000000014', 'Gardening and Yard Care', 'Lawn and Hedge Trimming', 'ሣርና የአጥር ተክሎች መቁረጥ'),
    ('11000000-0000-4000-8000-000000000042', '10000000-0000-4000-8000-000000000014', 'Gardening and Yard Care', 'Yard Cleanup', 'የግቢ ጽዳት'),
    ('11000000-0000-4000-8000-000000000043', '10000000-0000-4000-8000-000000000015', 'Pest Control', 'Cockroach Control', 'የበረሮ ቁጥጥር'),
    ('11000000-0000-4000-8000-000000000044', '10000000-0000-4000-8000-000000000015', 'Pest Control', 'Bed Bug Control', 'የትኋን ቁጥጥር'),
    ('11000000-0000-4000-8000-000000000045', '10000000-0000-4000-8000-000000000015', 'Pest Control', 'Rodent Control', 'የአይጥ ቁጥጥር')
) AS seed(id, parent_id, parent_name, name_en, name_am)
JOIN LATERAL (
    SELECT root.id FROM service_categories root
    WHERE root.parent_id IS NULL AND (root.id = seed.parent_id::uuid OR lower(root.name_en) = lower(seed.parent_name))
    ORDER BY (root.id = seed.parent_id::uuid) DESC
    LIMIT 1
) parent ON TRUE
ON CONFLICT DO NOTHING;
