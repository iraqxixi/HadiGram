/*
 * HadiGram: clean-room implementation of the AyuGram message mapper.
 * Written from the public call sites and entity schema only; no proprietary
 * AyuGram code was used. Based on AyuGram (GPL-2.0), credit @Radolyn.
 */

package com.radolyn.ayugram.proprietary;

import android.text.TextUtils;
import com.radolyn.ayugram.AyuConstants;
import com.radolyn.ayugram.AyuUtils;
import com.radolyn.ayugram.database.entities.AyuMessageBase;
import com.radolyn.ayugram.messages.AyuMessagesController;
import com.radolyn.ayugram.messages.AyuSavePreferences;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.ArrayList;

public class AyuMessageUtils {

    // ---------- peer helpers ----------

    public static long peerToDialogId(TLRPC.Peer peer) {
        if (peer == null) {
            return 0;
        }
        if (peer instanceof TLRPC.TL_peerUser) {
            return peer.user_id;
        }
        if (peer instanceof TLRPC.TL_peerChat) {
            return -peer.chat_id;
        }
        if (peer instanceof TLRPC.TL_peerChannel) {
            return -1000000000000L - peer.channel_id;
        }
        return 0;
    }

    public static TLRPC.Peer dialogIdToPeer(long dialogId) {
        if (dialogId > 0) {
            TLRPC.TL_peerUser peer = new TLRPC.TL_peerUser();
            peer.user_id = dialogId;
            return peer;
        }
        if (dialogId <= -1000000000000L) {
            TLRPC.TL_peerChannel peer = new TLRPC.TL_peerChannel();
            peer.channel_id = -1000000000000L - dialogId;
            return peer;
        }
        TLRPC.TL_peerChat peer = new TLRPC.TL_peerChat();
        peer.chat_id = -dialogId;
        return peer;
    }

    // ---------- TL serialization helpers ----------

    private static byte[] serialize(TLObject obj) {
        if (obj == null) {
            return null;
        }
        try {
            NativeByteBuffer buffer = new NativeByteBuffer(obj.getObjectSize());
            obj.serializeToStream(buffer);
            byte[] bytes = new byte[buffer.position()];
            buffer.rewind();
            buffer.buffer.get(bytes);
            buffer.reuse();
            return bytes;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] serializeList(ArrayList<? extends TLObject> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        try {
            int size = 4;
            for (TLObject obj : list) {
                size += obj.getObjectSize();
            }
            NativeByteBuffer buffer = new NativeByteBuffer(size);
            buffer.writeInt32(list.size());
            for (TLObject obj : list) {
                obj.serializeToStream(buffer);
            }
            byte[] bytes = new byte[buffer.position()];
            buffer.rewind();
            buffer.buffer.get(bytes);
            buffer.reuse();
            return bytes;
        } catch (Exception e) {
            return null;
        }
    }

    private static NativeByteBuffer wrap(byte[] bytes) throws Exception {
        NativeByteBuffer buffer = new NativeByteBuffer(bytes.length);
        buffer.buffer.put(bytes);
        buffer.rewind();
        return buffer;
    }

    // ---------- message -> entity ----------

    public static void map(AyuSavePreferences prefs, AyuMessageBase entity) {
        TLRPC.Message msg = prefs.getMessage();
        entity.userId = prefs.getUserId();
        entity.dialogId = prefs.getDialogId();
        entity.topicId = prefs.getTopicId();
        entity.messageId = prefs.getMessageId();
        entity.entityCreateDate = prefs.getRequestCatchTime();
        if (msg == null) {
            return;
        }
        entity.groupedId = msg.grouped_id;
        entity.peerId = peerToDialogId(msg.peer_id);
        entity.fromId = peerToDialogId(msg.from_id);
        entity.date = msg.date;
        entity.flags = msg.flags;
        entity.editDate = msg.edit_date;
        entity.views = msg.views;
        entity.text = msg.message;
        entity.textEntities = serializeList(msg.entities);
        if (msg.fwd_from != null) {
            entity.fwdFlags = msg.fwd_from.flags;
            entity.fwdFromId = peerToDialogId(msg.fwd_from.from_id);
            entity.fwdName = msg.fwd_from.from_name;
            entity.fwdDate = msg.fwd_from.date;
            entity.fwdPostAuthor = msg.fwd_from.post_author;
        }
        if (msg.reply_to != null) {
            entity.replyFlags = msg.reply_to.flags;
            entity.replyMessageId = msg.reply_to.reply_to_msg_id;
            entity.replyPeerId = peerToDialogId(msg.reply_to.reply_to_peer_id);
            entity.replyTopId = msg.reply_to.reply_to_top_id;
            entity.replyForumTopic = msg.reply_to.forum_topic;
        }
    }

    public static void mapMedia(AyuSavePreferences prefs, AyuMessageBase entity, boolean copyMedia) {
        TLRPC.Message msg = prefs.getMessage();
        entity.documentType = AyuConstants.DOCUMENT_TYPE_NONE;
        if (msg == null || msg.media == null) {
            return;
        }
        try {
            FileLoader fileLoader = FileLoader.getInstance(prefs.getAccountId());
            TLRPC.MessageMedia media = msg.media;
            if (media instanceof TLRPC.TL_messageMediaPhoto && media.photo != null) {
                entity.documentType = AyuConstants.DOCUMENT_TYPE_PHOTO;
                entity.thumbsSerialized = serializeList(media.photo.sizes);
                File path = fileLoader.getPathToMessage(msg);
                entity.mediaPath = saveMediaFile(msg, path, copyMedia);
                entity.hqThumbPath = entity.mediaPath;
            } else if (media instanceof TLRPC.TL_messageMediaDocument && media.document != null) {
                TLRPC.Document document = media.document;
                entity.documentType = MessageObject.isStickerDocument(document)
                        ? AyuConstants.DOCUMENT_TYPE_STICKER
                        : AyuConstants.DOCUMENT_TYPE_FILE;
                entity.mimeType = document.mime_type;
                entity.documentSerialized = serialize(document);
                entity.documentAttributesSerialized = serializeList(document.attributes);
                entity.thumbsSerialized = serializeList(document.thumbs);
                File path = fileLoader.getPathToMessage(msg);
                entity.mediaPath = saveMediaFile(msg, path, copyMedia);
                entity.hqThumbPath = thumbPath(fileLoader, document);
            } else if (media instanceof TLRPC.TL_messageMediaWebPage && media.webpage != null) {
                if (media.webpage.photo != null) {
                    entity.documentType = AyuConstants.DOCUMENT_TYPE_PHOTO;
                    entity.thumbsSerialized = serializeList(media.webpage.photo.sizes);
                    File path = fileLoader.getPathToMessage(msg);
                    entity.mediaPath = saveMediaFile(msg, path, copyMedia);
                    entity.hqThumbPath = entity.mediaPath;
                } else if (media.webpage.document != null) {
                    TLRPC.Document document = media.webpage.document;
                    entity.documentType = AyuConstants.DOCUMENT_TYPE_FILE;
                    entity.mimeType = document.mime_type;
                    entity.documentSerialized = serialize(document);
                    entity.documentAttributesSerialized = serializeList(document.attributes);
                    entity.thumbsSerialized = serializeList(document.thumbs);
                    File path = fileLoader.getPathToMessage(msg);
                    entity.mediaPath = saveMediaFile(msg, path, copyMedia);
                    entity.hqThumbPath = thumbPath(fileLoader, document);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String thumbPath(FileLoader fileLoader, TLRPC.Document document) {
        try {
            if (document.thumbs != null && !document.thumbs.isEmpty()) {
                TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, AndroidUtilities.getPhotoSize());
                if (size != null) {
                    File file = fileLoader.getPathToAttach(size, true);
                    if (file != null && file.exists()) {
                        return file.getAbsolutePath();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String saveMediaFile(TLRPC.Message msg, File path, boolean copyMedia) {
        if (path == null) {
            return null;
        }
        if (!copyMedia || !path.exists()) {
            return path.getAbsolutePath();
        }
        try {
            File dir = AyuMessagesController.attachmentsPath;
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File dest = new File(dir, AyuUtils.getFilename(msg, path));
            if (AndroidUtilities.copyFile(path, dest)) {
                return dest.getAbsolutePath();
            }
        } catch (Exception ignored) {
        }
        return path.getAbsolutePath();
    }

    // ---------- entity -> message ----------

    public static void map(AyuMessageBase entity, TLRPC.TL_message msg, int currentAccount) {
        msg.id = entity.messageId;
        msg.dialog_id = entity.dialogId;
        msg.grouped_id = entity.groupedId;
        msg.date = entity.date;
        msg.flags = entity.flags;
        msg.edit_date = entity.editDate;
        msg.views = entity.views;
        msg.message = entity.text != null ? entity.text : "";
        msg.peer_id = dialogIdToPeer(entity.peerId != 0 ? entity.peerId : entity.dialogId);
        if (entity.fromId != 0) {
            msg.from_id = dialogIdToPeer(entity.fromId);
        }
        msg.out = entity.fromId == entity.userId;
        msg.entities = deserializeEntities(entity.textEntities);
        if (entity.fwdFromId != 0 || !TextUtils.isEmpty(entity.fwdName) || entity.fwdDate != 0) {
            TLRPC.TL_messageFwdHeader fwd = new TLRPC.TL_messageFwdHeader();
            fwd.flags = entity.fwdFlags;
            if (entity.fwdFromId != 0) {
                fwd.from_id = dialogIdToPeer(entity.fwdFromId);
            }
            fwd.from_name = entity.fwdName;
            fwd.date = entity.fwdDate;
            fwd.post_author = entity.fwdPostAuthor;
            msg.fwd_from = fwd;
        }
        if (entity.replyMessageId != 0) {
            TLRPC.TL_messageReplyHeader reply = new TLRPC.TL_messageReplyHeader();
            reply.flags = entity.replyFlags;
            reply.reply_to_msg_id = entity.replyMessageId;
            if (entity.replyPeerId != 0) {
                reply.reply_to_peer_id = dialogIdToPeer(entity.replyPeerId);
            }
            reply.reply_to_top_id = entity.replyTopId;
            reply.forum_topic = entity.replyForumTopic;
            msg.reply_to = reply;
        }
    }

    private static ArrayList<TLRPC.MessageEntity> deserializeEntities(byte[] bytes) {
        ArrayList<TLRPC.MessageEntity> result = new ArrayList<>();
        if (bytes == null || bytes.length == 0) {
            return result;
        }
        try {
            NativeByteBuffer buffer = wrap(bytes);
            int count = buffer.readInt32(false);
            for (int i = 0; i < count; i++) {
                TLRPC.MessageEntity entity = TLRPC.MessageEntity.TLdeserialize(buffer, buffer.readInt32(false), false);
                if (entity != null) {
                    result.add(entity);
                }
            }
            buffer.reuse();
        } catch (Exception ignored) {
        }
        return result;
    }

    public static void mapMedia(AyuMessageBase entity, TLRPC.TL_message msg) {
        if (entity.documentType == AyuConstants.DOCUMENT_TYPE_NONE) {
            return;
        }
        try {
            if (!TextUtils.isEmpty(entity.mediaPath)) {
                msg.attachPath = entity.mediaPath;
            }
            if (entity.documentType == AyuConstants.DOCUMENT_TYPE_PHOTO) {
                TLRPC.TL_messageMediaPhoto media = new TLRPC.TL_messageMediaPhoto();
                TLRPC.TL_photo photo = new TLRPC.TL_photo();
                photo.sizes = deserializePhotoSizes(entity.thumbsSerialized);
                if (photo.sizes.isEmpty() && !TextUtils.isEmpty(entity.mediaPath)) {
                    TLRPC.TL_photoSize size = new TLRPC.TL_photoSize();
                    size.type = "x";
                    androidx.core.util.Pair<Integer, Integer> dim = AyuUtils.extractImageSizeFromFile(entity.mediaPath);
                    if (dim != null) {
                        size.w = dim.first;
                        size.h = dim.second;
                    }
                    size.location = new TLRPC.TL_fileLocationToBeDeprecated();
                    photo.sizes.add(size);
                }
                media.photo = photo;
                msg.media = media;
            } else {
                TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
                TLRPC.Document document = deserializeDocument(entity.documentSerialized);
                if (document == null) {
                    document = new TLRPC.TL_document();
                    document.mime_type = entity.mimeType;
                    document.attributes = deserializeAttributes(entity.documentAttributesSerialized);
                    document.thumbs = deserializePhotoSizes(entity.thumbsSerialized);
                }
                media.document = document;
                msg.media = media;
            }
        } catch (Exception ignored) {
        }
    }

    private static TLRPC.Document deserializeDocument(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            NativeByteBuffer buffer = wrap(bytes);
            TLRPC.Document document = TLRPC.Document.TLdeserialize(buffer, buffer.readInt32(false), false);
            buffer.reuse();
            return document;
        } catch (Exception e) {
            return null;
        }
    }

    private static ArrayList<TLRPC.PhotoSize> deserializePhotoSizes(byte[] bytes) {
        ArrayList<TLRPC.PhotoSize> result = new ArrayList<>();
        if (bytes == null || bytes.length == 0) {
            return result;
        }
        try {
            NativeByteBuffer buffer = wrap(bytes);
            int count = buffer.readInt32(false);
            for (int i = 0; i < count; i++) {
                TLRPC.PhotoSize size = TLRPC.PhotoSize.TLdeserialize(0, 0, 0, buffer, buffer.readInt32(false), false);
                if (size != null) {
                    result.add(size);
                }
            }
            buffer.reuse();
        } catch (Exception ignored) {
        }
        return result;
    }

    private static ArrayList<TLRPC.DocumentAttribute> deserializeAttributes(byte[] bytes) {
        ArrayList<TLRPC.DocumentAttribute> result = new ArrayList<>();
        if (bytes == null || bytes.length == 0) {
            return result;
        }
        try {
            NativeByteBuffer buffer = wrap(bytes);
            int count = buffer.readInt32(false);
            for (int i = 0; i < count; i++) {
                TLRPC.DocumentAttribute attribute = TLRPC.DocumentAttribute.TLdeserialize(buffer, buffer.readInt32(false), false);
                if (attribute != null) {
                    result.add(attribute);
                }
            }
            buffer.reuse();
        } catch (Exception ignored) {
        }
        return result;
    }
}
