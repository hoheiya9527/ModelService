package com.test.modelservice.semantic;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BERT WordPiece tokenizer used by bge-small-zh-v1.5.
 *
 * <p>The model's tokenizer_config sets {@code do_lower_case=false}, so text is not lowered.
 * Chinese characters are split per character, latin words per word, punctuation on its own.</p>
 */
final class BertWordPieceTokenizer {
    static final int DEFAULT_MAX_LENGTH = 32;
    private static final int MAX_INPUT_CHARS_PER_WORD = 100;

    static final class TokenizedInput {
        final long[] ids;
        final long[] attentionMask;
        final long[] tokenTypeIds;

        TokenizedInput(long[] ids, long[] attentionMask, long[] tokenTypeIds) {
            this.ids = ids;
            this.attentionMask = attentionMask;
            this.tokenTypeIds = tokenTypeIds;
        }
    }

    private final Map<String, Integer> vocab;
    private final int clsId;
    private final int sepId;
    private final int padId;
    private final int unkId;
    private final int maxLength;

    private BertWordPieceTokenizer(
            Map<String, Integer> vocab,
            int clsId,
            int sepId,
            int padId,
            int unkId,
            int maxLength) {
        this.vocab = vocab;
        this.clsId = clsId;
        this.sepId = sepId;
        this.padId = padId;
        this.unkId = unkId;
        this.maxLength = maxLength;
    }

    static BertWordPieceTokenizer fromAssets(Context context, String assetPath)
            throws IOException {
        Map<String, Integer> vocab = new LinkedHashMap<>(22000);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(context.getAssets().open(assetPath)))) {
            String line;
            int index = 0;
            while ((line = reader.readLine()) != null) {
                vocab.put(line, index++);
            }
        }
        return fromVocab(vocab, DEFAULT_MAX_LENGTH);
    }

    static BertWordPieceTokenizer fromVocab(Map<String, Integer> vocab, int maxLength) {
        Integer cls = vocab.get("[CLS]");
        Integer sep = vocab.get("[SEP]");
        Integer pad = vocab.get("[PAD]");
        Integer unk = vocab.get("[UNK]");
        return new BertWordPieceTokenizer(
                vocab,
                cls == null ? 101 : cls,
                sep == null ? 102 : sep,
                pad == null ? 0 : pad,
                unk == null ? 100 : unk,
                maxLength);
    }

    TokenizedInput encode(String text) {
        List<Integer> pieces = new ArrayList<>();
        for (String basic : basicTokenize(text)) {
            pieces.addAll(wordPiece(basic));
        }
        int contentLimit = Math.max(0, maxLength - 2);
        int contentSize = Math.min(pieces.size(), contentLimit);

        long[] ids = new long[maxLength];
        long[] mask = new long[maxLength];
        for (int i = 0; i < maxLength; i++) {
            ids[i] = padId;
        }
        ids[0] = clsId;
        mask[0] = 1L;
        for (int i = 0; i < contentSize; i++) {
            ids[i + 1] = pieces.get(i);
            mask[i + 1] = 1L;
        }
        int sepIndex = contentSize + 1;
        ids[sepIndex] = sepId;
        mask[sepIndex] = 1L;
        return new TokenizedInput(ids, mask, new long[maxLength]);
    }

    private List<Integer> wordPiece(String token) {
        List<Integer> result = new ArrayList<>();
        if (token.length() > MAX_INPUT_CHARS_PER_WORD) {
            result.add(unkId);
            return result;
        }
        int start = 0;
        while (start < token.length()) {
            int end = token.length();
            Integer found = null;
            while (start < end) {
                String piece = start > 0
                        ? "##" + token.substring(start, end)
                        : token.substring(start, end);
                Integer id = vocab.get(piece);
                if (id != null) {
                    found = id;
                    break;
                }
                end--;
            }
            if (found == null) {
                result.clear();
                result.add(unkId);
                return result;
            }
            result.add(found);
            start = end;
        }
        return result;
    }

    private List<String> basicTokenize(String text) {
        StringBuilder cleaned = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == 0 || ch == 0xFFFD || Character.isWhitespace(ch)) {
                cleaned.append(' ');
            } else if (isChinese(ch)) {
                cleaned.append(' ').append(ch).append(' ');
            } else {
                cleaned.append(ch);
            }
        }

        List<String> tokens = new ArrayList<>();
        for (String rawToken : cleaned.toString().split("\\s+")) {
            if (rawToken.isEmpty()) {
                continue;
            }
            int start = 0;
            for (int index = 0; index < rawToken.length(); index++) {
                if (!isPunctuation(rawToken.charAt(index))) {
                    continue;
                }
                if (index > start) {
                    tokens.add(rawToken.substring(start, index));
                }
                tokens.add(String.valueOf(rawToken.charAt(index)));
                start = index + 1;
            }
            if (start < rawToken.length()) {
                tokens.add(rawToken.substring(start));
            }
        }
        return tokens;
    }

    private static boolean isChinese(char ch) {
        int code = ch;
        return (code >= 0x4E00 && code <= 0x9FFF)
                || (code >= 0x3400 && code <= 0x4DBF)
                || (code >= 0xF900 && code <= 0xFAFF);
    }

    private static boolean isPunctuation(char ch) {
        int code = ch;
        if ((code >= 33 && code <= 47)
                || (code >= 58 && code <= 64)
                || (code >= 91 && code <= 96)
                || (code >= 123 && code <= 126)) {
            return true;
        }
        switch (Character.getType(ch)) {
            case Character.CONNECTOR_PUNCTUATION:
            case Character.DASH_PUNCTUATION:
            case Character.START_PUNCTUATION:
            case Character.END_PUNCTUATION:
            case Character.INITIAL_QUOTE_PUNCTUATION:
            case Character.FINAL_QUOTE_PUNCTUATION:
            case Character.OTHER_PUNCTUATION:
                return true;
            default:
                return false;
        }
    }
}
