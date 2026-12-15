-- #287 Expo `expo.expo.changed` 스냅샷의 features[].effectiveEnabled를 key→boolean으로 둔다. null(옛 행·tombstone·해석 불가)이면 동기 조회한다.
ALTER TABLE tb_expo_projection ADD COLUMN features jsonb;
