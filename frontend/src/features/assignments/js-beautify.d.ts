declare module 'js-beautify/js/lib/beautifier.min.js' {
  type Formatter = (source: string, options: {
    indent_size: number
    indent_inner_html: boolean
    wrap_line_length: number
    extra_liners: string[]
    end_with_newline: boolean
    eol: string
  }) => string

  const beautifier: { html: Formatter; css: Formatter; js: Formatter }
  export default beautifier
}
