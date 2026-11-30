export function reestimateMaterials(meetingId, memberId, round, loader) {
  let pending
  const entry = {
    key: `${meetingId}:${memberId}:${round}`,
    label: '看到的材料', record: null, emptyText: '',
    async load() {
      if (entry.record) return entry.record
      if (!pending) {
        pending = (async () => {
          if (!loader) throw new Error('材料读取接口不可用')
          const record = await loader({ meetingId, memberId, round })
          if (typeof record?.recorded !== 'boolean') throw new Error('材料记录格式不完整')
          entry.record = record
          entry.emptyText = record.recorded ? '' : '这场会议没有记录复估时看到的材料'
          return record
        })()
      }
      try { return await pending } finally { pending = null }
    }
  }
  return entry
}

export function rawRepliesOf(record) {
  const saved = record?.rawReplies
  if (typeof saved?.first !== 'string' && typeof saved?.rewrite !== 'string') return null
  return { label: '原始回复',
    ...(typeof saved.first === 'string' ? { first: saved.first } : {}),
    ...(typeof saved.rewrite === 'string' ? { rewrite: saved.rewrite } : {}),
    reason: record.reason || '', rewriteReason: record.rewriteReason || '' }
}
