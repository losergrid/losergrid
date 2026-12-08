import { useState } from 'react'
import { CheckIcon, CopyIcon } from 'lucide-react'
import { Button } from '@/components/ui/button'

export interface CopyButtonProps {
    /** Text to put on the clipboard. */
    value: string
    /** Accessible label; defaults to "Copy". */
    label?: string
}

/** Small icon button that copies `value` and briefly shows a check mark. */
export function CopyButton({ value, label = 'Copy' }: CopyButtonProps) {
    const [copied, setCopied] = useState(false)
    return (
        <Button
            type="button"
            variant="ghost"
            size="icon"
            className="size-7"
            aria-label={label}
            title={label}
            onClick={async () => {
                await navigator.clipboard.writeText(value)
                setCopied(true)
                setTimeout(() => setCopied(false), 1500)
            }}
        >
            {copied ? <CheckIcon /> : <CopyIcon />}
        </Button>
    )
}
