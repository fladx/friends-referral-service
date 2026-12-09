-- Optional synthetic fixtures from the case. Docker runs this script on a fresh volume.
INSERT INTO app_user(id, login, referral_code) VALUES
  ('00000000-0000-0000-0000-000000000001', 'user1', 'DEMO0001'),
  ('00000000-0000-0000-0000-000000000002', 'user2', 'DEMO0002'),
  ('00000000-0000-0000-0000-000000000003', 'user3', 'DEMO0003'),
  ('00000000-0000-0000-0000-000000000004', 'user4', 'DEMO0004'),
  ('00000000-0000-0000-0000-000000000005', 'user5', 'DEMO0005');
