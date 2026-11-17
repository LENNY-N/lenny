-- Stable UUIDs and conflict-safe inserts preserve administrator-managed and pre-existing rows.
INSERT INTO service_categories (id, parent_id, name_en, name_am, description, active, created_at, updated_at) VALUES
('10000000-0000-4000-8000-000000000001', NULL, 'Plumbing', 'የቧንቧ ሥራ', 'Water supply, drainage, fixture installation, and plumbing repairs.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000002', NULL, 'Electrical', 'የኤሌክትሪክ ሥራ', 'Residential and small-business electrical installation and repair.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000003', NULL, 'House Cleaning', 'የቤት ጽዳት', 'Routine, deep, and move-related home cleaning.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000004', NULL, 'Carpentry', 'የእንጨት ሥራ', 'Furniture, doors, cabinets, and custom woodwork.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000005', NULL, 'Painting', 'የቀለም ሥራ', 'Interior and exterior surface preparation and painting.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000006', NULL, 'Appliance Repair', 'የቤት ኤሌክትሪክ ዕቃዎች ጥገና', 'Diagnosis and repair of common household appliances.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000007', NULL, 'Air Conditioning/Refrigeration', 'የአየር ማቀዝቀዣና የማቀዝቀዣ ጥገና', 'Air-conditioning, refrigerator, and cold-room service.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000008', NULL, 'General Maintenance', 'አጠቃላይ ጥገና', 'Small repairs, installations, and general property maintenance.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000009', NULL, 'Pest Control', 'ተባይ መከላከል', 'Household pest inspection, treatment, and prevention.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('10000000-0000-4000-8000-000000000010', NULL, 'Moving Services', 'የዕቃ ማጓጓዣ አገልግሎት', 'Home and office packing, moving, and unpacking.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT DO NOTHING;

INSERT INTO service_categories (id, parent_id, name_en, name_am, description, active, created_at, updated_at)
SELECT v.id::UUID, parent.id, v.name_en, v.name_am, NULL, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM (VALUES
('11000000-0000-4000-8000-000000000001', 'Plumbing', 'Leak Repair', 'የውሃ ፍሳሽ ጥገና'),
('11000000-0000-4000-8000-000000000002', 'Plumbing', 'Pipe Installation', 'የቧንቧ ዝርጋታ'),
('11000000-0000-4000-8000-000000000003', 'Plumbing', 'Drain Unclogging', 'የፍሳሽ መስመር ማጽዳት'),
('11000000-0000-4000-8000-000000000004', 'Electrical', 'Wiring and Rewiring', 'የኤሌክትሪክ ሽቦ ዝርጋታ'),
('11000000-0000-4000-8000-000000000005', 'Electrical', 'Lighting Installation', 'የመብራት ተከላ'),
('11000000-0000-4000-8000-000000000006', 'Electrical', 'Electrical Fault Repair', 'የኤሌክትሪክ ብልሽት ጥገና'),
('11000000-0000-4000-8000-000000000007', 'House Cleaning', 'Regular Cleaning', 'መደበኛ የቤት ጽዳት'),
('11000000-0000-4000-8000-000000000008', 'House Cleaning', 'Deep Cleaning', 'ጥልቅ የቤት ጽዳት'),
('11000000-0000-4000-8000-000000000009', 'House Cleaning', 'Move-in/Move-out Cleaning', 'የመግቢያና መውጫ ጽዳት'),
('11000000-0000-4000-8000-000000000010', 'Carpentry', 'Furniture Repair', 'የቤት ዕቃ ጥገና'),
('11000000-0000-4000-8000-000000000011', 'Carpentry', 'Custom Furniture', 'ብጁ የእንጨት ዕቃ'),
('11000000-0000-4000-8000-000000000012', 'Carpentry', 'Door and Cabinet Repair', 'የበርና ካቢኔ ጥገና'),
('11000000-0000-4000-8000-000000000013', 'Painting', 'Interior Painting', 'የውስጥ ቀለም ሥራ'),
('11000000-0000-4000-8000-000000000014', 'Painting', 'Exterior Painting', 'የውጭ ቀለም ሥራ'),
('11000000-0000-4000-8000-000000000015', 'Painting', 'Surface Preparation', 'የቀለም ቦታ ዝግጅት'),
('11000000-0000-4000-8000-000000000016', 'Appliance Repair', 'Washing Machine Repair', 'የልብስ ማጠቢያ ማሽን ጥገና'),
('11000000-0000-4000-8000-000000000017', 'Appliance Repair', 'Oven and Stove Repair', 'የምድጃ ጥገና'),
('11000000-0000-4000-8000-000000000018', 'Appliance Repair', 'Water Heater Repair', 'የውሃ ማሞቂያ ጥገና'),
('11000000-0000-4000-8000-000000000019', 'Air Conditioning/Refrigeration', 'AC Installation and Repair', 'የአየር ማቀዝቀዣ ተከላና ጥገና'),
('11000000-0000-4000-8000-000000000020', 'Air Conditioning/Refrigeration', 'Refrigerator Repair', 'የማቀዝቀዣ ጥገና'),
('11000000-0000-4000-8000-000000000021', 'Air Conditioning/Refrigeration', 'Cold Room Service', 'የቀዝቃዛ ክፍል ጥገና'),
('11000000-0000-4000-8000-000000000022', 'General Maintenance', 'Handyman Service', 'አጠቃላይ የቤት ጥገና'),
('11000000-0000-4000-8000-000000000023', 'General Maintenance', 'Fixture Installation', 'የቤት ቋሚ ዕቃዎች ተከላ'),
('11000000-0000-4000-8000-000000000024', 'General Maintenance', 'Minor Repairs', 'አነስተኛ ጥገናዎች'),
('11000000-0000-4000-8000-000000000025', 'Pest Control', 'Cockroach Control', 'በረሮ ማጥፋት'),
('11000000-0000-4000-8000-000000000026', 'Pest Control', 'Rodent Control', 'አይጥ መከላከል'),
('11000000-0000-4000-8000-000000000027', 'Pest Control', 'Bed Bug Treatment', 'ትኋን ማጥፋት'),
('11000000-0000-4000-8000-000000000028', 'Moving Services', 'Home Moving', 'የቤት ዕቃ ማጓጓዣ'),
('11000000-0000-4000-8000-000000000029', 'Moving Services', 'Office Moving', 'የቢሮ ዕቃ ማጓጓዣ'),
('11000000-0000-4000-8000-000000000030', 'Moving Services', 'Packing and Unpacking', 'ዕቃ ማሸግና መፍታት')
) AS v(id, parent_name, name_en, name_am)
JOIN service_categories parent ON parent.parent_id IS NULL AND LOWER(parent.name_en) = LOWER(v.parent_name)
ON CONFLICT DO NOTHING;
