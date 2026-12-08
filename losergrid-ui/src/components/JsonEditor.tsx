import { useMemo } from 'react'
import CodeMirror from '@uiw/react-codemirror'
import { json } from '@codemirror/lang-json'
import { CheckCircle2Icon, XCircleIcon } from 'lucide-react'
import { cn } from '@/lib/utils'

export interface JsonEditorProps {
    /** JSON text. */
    value: string
    /** Called with the new text on every edit. Omit with `readOnly`. */
    onChange?: (value: string) => void
    readOnly?: boolean
    /** CSS height of the editor, default "320px". */
    height?: string
    className?: string
    /** Called when validity changes on edit, so the page can disable Save. */
    onValidChange?: (valid: boolean) => void
}

/** Returns an error message, or null when `text` is valid JSON. */
export function jsonError(text: string): string | null {
    try {
        JSON.parse(text)
        return null
    } catch (e) {
        return (e as Error).message
    }
}

/** CodeMirror JSON editor with a validity indicator under it. */
export function JsonEditor({
    value,
    onChange,
    readOnly,
    height = '320px',
    className,
    onValidChange,
}: JsonEditorProps) {
    const error = useMemo(() => jsonError(value), [value])
    return (
        <div className={cn('overflow-hidden rounded-md border', className)}>
            <CodeMirror
                value={value}
                height={height}
                extensions={[json()]}
                readOnly={readOnly}
                editable={!readOnly}
                basicSetup={{ lineNumbers: true, foldGutter: true }}
                onChange={(v) => {
                    onChange?.(v)
                    onValidChange?.(jsonError(v) === null)
                }}
            />
            <div
                className={cn(
                    'flex items-center gap-1.5 border-t px-3 py-1.5 text-xs',
                    error ? 'text-destructive' : 'text-muted-foreground',
                )}
                aria-live="polite"
            >
                {error ? (
                    <XCircleIcon className="size-3.5" />
                ) : (
                    <CheckCircle2Icon className="size-3.5" />
                )}
                {error ? `Invalid JSON: ${error}` : 'Valid JSON'}
            </div>
        </div>
    )
}
