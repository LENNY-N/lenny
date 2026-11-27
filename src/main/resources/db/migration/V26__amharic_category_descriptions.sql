ALTER TABLE service_categories ADD COLUMN description_am VARCHAR(1000);

-- Translate only the original catalog descriptions. Preserve administrator-edited descriptions.
UPDATE service_categories AS category
SET description_am = seed.description_am
FROM (VALUES
    ('10000000-0000-4000-8000-000000000001', 'Water supply, drainage, fixture installation, and plumbing repairs.', 'የውሃ አቅርቦት፣ የፍሳሽ ማስወገጃ፣ የቧንቧ ዕቃዎች ተከላ እና ጥገና።'),
    ('10000000-0000-4000-8000-000000000002', 'Residential and small-business electrical installation and repair.', 'የቤት እና የአነስተኛ ንግድ ቦታዎች የኤሌክትሪክ ተከላ እና ጥገና።'),
    ('10000000-0000-4000-8000-000000000003', 'Routine, deep, and move-related home cleaning.', 'መደበኛ፣ ጥልቅ እና ከቤት ዝውውር ጋር የተያያዘ ጽዳት።'),
    ('10000000-0000-4000-8000-000000000004', 'Furniture, doors, cabinets, and custom woodwork.', 'የቤት ዕቃዎች፣ በሮች፣ ቁምሳጥኖች እና ብጁ የእንጨት ሥራ።'),
    ('10000000-0000-4000-8000-000000000005', 'Interior and exterior surface preparation and painting.', 'የውስጥ እና የውጭ ቦታ ማዘጋጀት እና ቀለም መቀባት።'),
    ('10000000-0000-4000-8000-000000000006', 'Diagnosis and repair of common household appliances.', 'የተለመዱ የቤት ኤሌክትሪክ ዕቃዎች ብልሽት ምርመራ እና ጥገና።'),
    ('10000000-0000-4000-8000-000000000007', 'Air-conditioning, refrigerator, and cold-room service.', 'የአየር ማቀዝቀዣ፣ የፍሪጅ እና የቀዝቃዛ ማከማቻ ክፍል አገልግሎት።'),
    ('10000000-0000-4000-8000-000000000008', 'Small repairs, installations, and general property maintenance.', 'አነስተኛ ጥገናዎች፣ ተከላዎች እና አጠቃላይ የሕንፃ ጥገና።'),
    ('10000000-0000-4000-8000-000000000009', 'Individual or recurring tutoring sessions.', 'ነጠላ ወይም ተደጋጋሚ የግል ትምህርት።')
) AS seed(id, description, description_am)
WHERE category.id = seed.id::uuid AND category.description = seed.description;
