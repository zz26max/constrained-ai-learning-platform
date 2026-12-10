const languages = {
  'index.html': 'html',
  'style.css': 'css',
  'script.js': 'js',
} as const

export type FormattableFile = keyof typeof languages

export function canFormatEditorFile(file: string): file is FormattableFile {
  return Object.hasOwn(languages, file)
}

export async function formatEditorSource(file: FormattableFile, source: string): Promise<string> {
  if (!source.trim()) return source
  const { default: beautifier } = await import('js-beautify/js/lib/beautifier.min.js')
  return beautifier[languages[file]](source, {
    indent_size: 2,
    indent_inner_html: true,
    wrap_line_length: 0,
    extra_liners: [],
    end_with_newline: /[\r\n]$/.test(source),
    eol: source.includes('\r\n') ? '\r\n' : '\n',
  })
}
