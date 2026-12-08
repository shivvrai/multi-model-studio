-- Support upvote/downvote feedback on Ask assistant messages and link directly to Improvements (compare_feedback).

ALTER TABLE ask_messages
    ADD COLUMN rating SMALLINT CHECK (rating IN (-1, 1));

ALTER TABLE compare_feedback
    ADD COLUMN ask_message_id BIGINT REFERENCES ask_messages(id) ON DELETE CASCADE;

CREATE UNIQUE INDEX uq_compare_feedback_ask_msg_user
    ON compare_feedback(ask_message_id, user_id)
    WHERE ask_message_id IS NOT NULL;

CREATE INDEX idx_compare_feedback_ask_msg
    ON compare_feedback(ask_message_id)
    WHERE ask_message_id IS NOT NULL;
