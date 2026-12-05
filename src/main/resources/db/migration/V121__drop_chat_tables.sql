-- Direct messages between friends were removed (D-CHAT-1). V096 and V097 stay as they ran; this drops what they made.
-- Children before parents, although each table's foreign keys would also let a cascade do it.
drop table if exists chat_socket_tickets;
drop table if exists chat_image_uploads;
drop table if exists chat_messages;
drop table if exists chat_participants;
drop table if exists chat_conversations;
