-- Sample learning content for a local database.
--
-- Not a migration, and deliberately so: CONTRIBUTING.md keeps demo data out of
-- versioned schema. It is also not in docker/postgres-init, which runs before
-- Flyway and so before these tables exist. Run it by hand once the application
-- has started at least once:
--
--   psql "$DATABASE_URL" -f docker/local-content-fixture.sql
--
-- Inserting straight into module tables is what a fixture does; application
-- code still goes through the owning module's service. Re-running is safe -
-- every insert keys on the slug and does nothing if it is already there.
--
-- What this makes usable without any further setup:
--   - flashcards     yes, minus pronunciation audio
--   - dictation      no. Dictation is listening, and the clips are not here.
--                    Upload four files to the learning bucket under the keys
--                    below and it works:
--                      mc alias set local http://localhost:9000 <key> <secret>
--                      mc cp line-1.wav local/learning/dictation/airport/1.wav
--
-- Exams are not seeded here; the ten mock papers come from the data pipeline.

-- The application's tables live in the englow3 schema, not public - psql
-- connects with the default search_path and would not find one of them.
set search_path to englow3;

do $$
declare
    author_id uuid;
    set_id uuid;
    lesson_id uuid;
begin
    perform set_config('search_path', 'englow3', true);

    -- Every content row records who wrote it. Any account will do for a
    -- fixture, but one has to exist: signing in through Supabase once creates
    -- it. Failing loudly beats inserting a user row that Supabase does not know
    -- about, which would then collide on the next sign-in.
    select id into author_id from users order by created_at limit 1;
    if author_id is null then
        raise exception 'No user rows yet. Sign in through the app once, then re-run this fixture.';
    end if;

    ------------------------------------------------------------------ flashcards
    if not exists (select 1 from flashcard_sets where slug = 'toeic-core-office') then
        set_id := gen_random_uuid();
        insert into flashcard_sets (id, slug, name, description, topic, target_level, status,
                                    created_by_user_id, published_at)
        values (set_id, 'toeic-core-office', 'TOEIC Core: Office & Meetings',
                'Từ vựng hay gặp trong email công việc và các cuộc họp.', 'Work', 'B1', 'PUBLISHED',
                author_id, now());

        insert into flashcards (id, flashcard_set_id, order_no, lemma, part_of_speech, sense_label,
                                ipa_us, ipa_uk, definition_en, definition_vi, example_sentence,
                                example_translation_vi, mnemonic_tip_vi, cefr_level)
        values
            (gen_random_uuid(), set_id, 1, 'agenda', 'noun', 'agenda (meeting)', '/əˈdʒendə/', '/əˈdʒendə/',
             'A list of items to be discussed at a meeting.', 'Chương trình nghị sự, danh sách việc cần bàn.',
             'Please send the agenda before Friday.', 'Hãy gửi chương trình họp trước thứ Sáu.',
             'Nhớ "a-gen-da" - ghi ra "da" những việc cần bàn.', 'B1'),
            (gen_random_uuid(), set_id, 2, 'postpone', 'verb', 'postpone (delay)', '/poʊstˈpoʊn/', '/pəʊstˈpəʊn/',
             'To move an event to a later time.', 'Hoãn lại sang lúc khác.',
             'We had to postpone the launch by two weeks.', 'Chúng tôi phải hoãn buổi ra mắt hai tuần.',
             '"post" = sau, "pone" = đặt - đặt lại về sau.', 'B1'),
            (gen_random_uuid(), set_id, 3, 'invoice', 'noun', 'invoice (bill)', '/ˈɪnvɔɪs/', '/ˈɪnvɔɪs/',
             'A document asking for payment for goods or services.', 'Hoá đơn yêu cầu thanh toán.',
             'The invoice is due within thirty days.', 'Hoá đơn phải thanh toán trong ba mươi ngày.',
             null, 'B1'),
            (gen_random_uuid(), set_id, 4, 'attend', 'verb', 'attend (be present)', '/əˈtend/', '/əˈtend/',
             'To be present at an event.', 'Tham dự, có mặt.',
             'All managers must attend the quarterly review.', 'Tất cả quản lý phải dự buổi tổng kết quý.',
             null, 'A2'),
            (gen_random_uuid(), set_id, 5, 'deadline', 'noun', 'deadline (time limit)', '/ˈdedlaɪn/', '/ˈdedlaɪn/',
             'The latest time by which something must be finished.', 'Hạn chót.',
             'The deadline for the report is Monday morning.', 'Hạn chót nộp báo cáo là sáng thứ Hai.',
             null, 'A2'),
            (gen_random_uuid(), set_id, 6, 'reimburse', 'verb', 'reimburse (pay back)', '/ˌriːɪmˈbɜːrs/', '/ˌriːɪmˈbɜːs/',
             'To pay someone back money they have spent.', 'Hoàn tiền cho ai đó đã chi.',
             'The company will reimburse your travel costs.', 'Công ty sẽ hoàn tiền chi phí đi lại cho bạn.',
             'Nghĩ "re-im-purse" - trả lại vào ví.', 'B2'),
            (gen_random_uuid(), set_id, 7, 'vendor', 'noun', 'vendor (supplier)', '/ˈvendər/', '/ˈvendə/',
             'A company that sells goods or services to another company.', 'Nhà cung cấp.',
             'We are comparing quotes from three vendors.', 'Chúng tôi đang so báo giá từ ba nhà cung cấp.',
             null, 'B1'),
            (gen_random_uuid(), set_id, 8, 'draft', 'noun', 'draft (early version)', '/dræft/', '/drɑːft/',
             'An early version of a document.', 'Bản nháp.',
             'Send me a first draft by Wednesday.', 'Gửi tôi bản nháp đầu tiên vào thứ Tư.',
             null, 'B1');
    end if;

    ---------------------------------------------------------------- dictation
    -- Object keys only. Nothing plays until audio exists at these keys; see the
    -- header for the two commands that put it there.
    if not exists (select 1 from dictation_lessons where slug = 'at-the-airport') then
        lesson_id := gen_random_uuid();
        insert into dictation_lessons (id, slug, title, topic, target_level, status,
                                       created_by_user_id, published_at)
        values (lesson_id, 'at-the-airport', 'At the Airport', 'Travel', 'A2', 'PUBLISHED', author_id, now());

        insert into dictation_sentences (id, dictation_lesson_id, order_no, text, translation_vi,
                                         audio_object_key, audio_duration_seconds, hint_word_count,
                                         hint_first_letters, hint_reveal_word, hint_partial_transcript)
        values
            (gen_random_uuid(), lesson_id, 1, 'Could you tell me where the check-in desk is?',
             'Bạn chỉ giúp tôi quầy làm thủ tục ở đâu được không?',
             'dictation/airport/1.wav', 4, 9, 'C y t m w t c-i d i?', 'check-in', 'Could you tell me ___ ___ ___ ___ ___'),
            (gen_random_uuid(), lesson_id, 2, 'My flight has been delayed by two hours.',
             'Chuyến bay của tôi bị hoãn hai tiếng.',
             'dictation/airport/2.wav', 3, 8, 'M f h b d b t h.', 'delayed', 'My flight has been ___ ___ ___ ___'),
            (gen_random_uuid(), lesson_id, 3, 'I would like a seat by the window, please.',
             'Cho tôi một chỗ cạnh cửa sổ.',
             'dictation/airport/3.wav', 4, 9, 'I w l a s b t w, p.', 'window', 'I would like a ___ ___ ___ ___, ___'),
            (gen_random_uuid(), lesson_id, 4, 'Do I need to collect my luggage here?',
             'Tôi có cần lấy hành lý ở đây không?',
             'dictation/airport/4.wav', 3, 8, 'D I n t c m l h?', 'luggage', 'Do I need to ___ ___ ___ ___');
    end if;

    raise notice 'Local content fixture applied.';
end $$;
