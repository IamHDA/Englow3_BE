-- Direct messages between learners are taken out of the product: the conversations, their messages, the image uploads
-- and the single-use socket tickets go with the feature. Nothing outside the chat module read these tables, and no
-- other table refers to them. The AI tutor's conversations are a different thing and stay (tutor_conversations,
-- tutor_messages).
--
-- Images that were sent stay in the private chat bucket until it is emptied by hand: a migration has no business
-- deleting objects behind the storage API.
drop table chat_socket_tickets;
drop table chat_image_uploads;
drop table chat_messages;
drop table chat_participants;
drop table chat_conversations;
