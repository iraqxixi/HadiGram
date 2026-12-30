/*
 * HadiGram: clean-room implementation of the AyuGram history hook.
 * Written from the public call site in ChatActivity and the public DAO
 * only; no proprietary AyuGram code was used. Based on AyuGram
 * (GPL-2.0), credit @Radolyn.
 */

package com.radolyn.ayugram.proprietary;

import android.util.Pair;
import android.util.SparseArray;
import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.database.entities.DeletedMessageFull;
import com.radolyn.ayugram.database.entities.DeletedMessageReaction;
import com.radolyn.ayugram.messages.AyuMessagesController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public class AyuHistoryHook {

    public static Pair<Integer, Integer> getMinAndMaxIds(ArrayList<MessageObject> messArr) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        if (messArr != null) {
            for (MessageObject obj : messArr) {
                if (obj == null || obj.messageOwner == null) {
                    continue;
                }
                int id = obj.getId();
                if (id <= 0) {
                    continue;
                }
                if (id < min) {
                    min = id;
                }
                if (id > max) {
                    max = id;
                }
            }
        }
        if (min == Integer.MAX_VALUE) {
            min = 0;
            max = 0;
        }
        return new Pair<>(min, max);
    }

    public static void doHook(int currentAccount, ArrayList<MessageObject> messArr,
                              SparseArray<MessageObject>[] messagesDict,
                              int startId, int endId, long dialogId, int limit,
                              long topicId, boolean isSecretChat) {
        try {
            if (!AyuConfig.saveDeletedMessages || messArr == null) {
                return;
            }
            long userId = UserConfig.getInstance(currentAccount).getClientUserId();
            List<DeletedMessageFull> deleted = AyuMessagesController.getInstance()
                    .getMessages(userId, dialogId, topicId, startId, endId, limit);
            if (deleted == null || deleted.isEmpty()) {
                return;
            }

            HashSet<Integer> existing = new HashSet<>();
            for (MessageObject obj : messArr) {
                if (obj != null) {
                    existing.add(obj.getId());
                }
            }
            if (messagesDict != null) {
                for (SparseArray<MessageObject> dict : messagesDict) {
                    if (dict == null) {
                        continue;
                    }
                    for (int i = 0; i < dict.size(); i++) {
                        existing.add(dict.keyAt(i));
                    }
                }
            }

            for (DeletedMessageFull full : deleted) {
                if (full == null || full.message == null) {
                    continue;
                }
                int messageId = full.message.messageId;
                if (existing.contains(messageId)) {
                    continue;
                }
                TLRPC.TL_message msg = new TLRPC.TL_message();
                AyuMessageUtils.map(full.message, msg, currentAccount);
                AyuMessageUtils.mapMedia(full.message, msg);
                msg.ayuDeleted = true;
                msg.reactions = mapReactions(full.reactions);

                MessageObject obj = new MessageObject(currentAccount, msg, false, true);
                obj.messageOwner.ayuDeleted = true;

                // messArr is ordered newest-first; insert keeping that order.
                int insertAt = messArr.size();
                for (int i = 0; i < messArr.size(); i++) {
                    if (messArr.get(i).getId() < messageId) {
                        insertAt = i;
                        break;
                    }
                }
                messArr.add(insertAt, obj);
                existing.add(messageId);
            }
        } catch (Exception ignored) {
        }
    }

    private static TLRPC.TL_messageReactions mapReactions(List<DeletedMessageReaction> reactions) {
        if (reactions == null || reactions.isEmpty()) {
            return null;
        }
        TLRPC.TL_messageReactions result = new TLRPC.TL_messageReactions();
        result.results = new ArrayList<>();
        for (DeletedMessageReaction saved : reactions) {
            TLRPC.TL_reactionCount reaction = new TLRPC.TL_reactionCount();
            reaction.count = saved.count;
            reaction.chosen = saved.selfSelected;
            if (saved.isCustom) {
                TLRPC.TL_reactionCustomEmoji custom = new TLRPC.TL_reactionCustomEmoji();
                custom.document_id = saved.documentId;
                reaction.reaction = custom;
            } else if (saved.emoticon != null) {
                TLRPC.TL_reactionEmoji emoji = new TLRPC.TL_reactionEmoji();
                emoji.emoticon = saved.emoticon;
                reaction.reaction = emoji;
            } else {
                continue;
            }
            result.results.add(reaction);
        }
        return result.results.isEmpty() ? null : result;
    }
}
