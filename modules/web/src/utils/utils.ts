export const isNullOrBlank = (string: string | null | undefined | number) =>
  string == null ||
  (string as string).length === 0 ||
  /^\s+$/.test(string as string)

/**
 * 验证输入的URL是否符合阅读后端地址规则
 * @param allowedProtocols 允许的协议，默认`["https:", "http:"]`
 */
export const validatorHttpUrl = (
  http_url: string | URL,
  allowedProtocols: string[] = ['https:', 'http:'],
) => {
  try {
    const url = new URL(http_url)
    const { protocol } = url
    if (!allowedProtocols.includes(protocol))
      throw new Error(
        `Expected protocol ${allowedProtocols.join('/')}, but ${protocol}`,
      )
    return true
  } catch {
    return false
  }
}
