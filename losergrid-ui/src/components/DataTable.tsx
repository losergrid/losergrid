import { useState, type ReactNode } from 'react'
import {
    flexRender,
    getCoreRowModel,
    useReactTable,
    type ColumnDef,
    type RowSelectionState,
} from '@tanstack/react-table'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Skeleton } from '@/components/ui/skeleton'
import {
    Table,
    TableBody,
    TableCell,
    TableHead,
    TableHeader,
    TableRow,
} from '@/components/ui/table'
import { EmptyState } from '@/components/EmptyState'

export interface DataTableProps<T> {
    /** TanStack Table column definitions. */
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    columns: ColumnDef<T, any>[]
    data: T[]
    /** Stable row id; defaults to `row.uuid`, then the row index. */
    getRowId?: (row: T, index: number) => string
    /** Show skeleton rows instead of data. */
    isLoading?: boolean
    /** Shown when `data` is empty. Default: an EmptyState "Nothing here yet". */
    empty?: ReactNode
    /** Add a checkbox column with select-all. */
    selectable?: boolean
    /** Called with the selected rows whenever the selection changes. Remount (change `key`) to clear it. */
    onSelectionChange?: (rows: T[]) => void
    onRowClick?: (row: T) => void
    /** Whether another page exists (typically `!!envelope.cursor`). Shows "Load more". */
    hasMore?: boolean
    /** Fetch the next page using the cursor. */
    onLoadMore?: () => void
    isLoadingMore?: boolean
}

/** Generic table with optional row selection, loading and empty states and cursor-driven "Load more". */
export function DataTable<T>({
    columns,
    data,
    getRowId,
    isLoading,
    empty,
    selectable,
    onSelectionChange,
    onRowClick,
    hasMore,
    onLoadMore,
    isLoadingMore,
}: DataTableProps<T>) {
    const [selection, setSelection] = useState<RowSelectionState>({})
    const rowId = getRowId ?? ((row: T, i: number) => (row as { uuid?: string }).uuid ?? String(i))

    const selectColumn: ColumnDef<T> = {
        id: '_select',
        header: ({ table }) => (
            <Checkbox
                aria-label="Select all"
                checked={
                    table.getIsAllRowsSelected()
                        ? true
                        : table.getIsSomeRowsSelected()
                          ? 'indeterminate'
                          : false
                }
                onCheckedChange={(v) => table.toggleAllRowsSelected(v === true)}
            />
        ),
        cell: ({ row }) => (
            <Checkbox
                aria-label="Select row"
                checked={row.getIsSelected()}
                onClick={(e) => e.stopPropagation()}
                onCheckedChange={(v) => row.toggleSelected(v === true)}
            />
        ),
    }

    const table = useReactTable({
        data,
        columns: selectable ? [selectColumn, ...columns] : columns,
        getCoreRowModel: getCoreRowModel(),
        getRowId: rowId,
        state: { rowSelection: selection },
        enableRowSelection: !!selectable,
        onRowSelectionChange: (updater) => {
            const next = typeof updater === 'function' ? updater(selection) : updater
            setSelection(next)
            onSelectionChange?.(data.filter((r, i) => next[rowId(r, i)]))
        },
    })

    const colCount = table.getAllColumns().length

    return (
        <div>
            <div className="rounded-md border bg-card">
                <Table>
                    <TableHeader>
                        {table.getHeaderGroups().map((hg) => (
                            <TableRow key={hg.id} className="hover:bg-transparent">
                                {hg.headers.map((h) => (
                                    <TableHead
                                        key={h.id}
                                        className={h.id === '_select' ? 'w-10' : undefined}
                                    >
                                        {h.isPlaceholder
                                            ? null
                                            : flexRender(h.column.columnDef.header, h.getContext())}
                                    </TableHead>
                                ))}
                            </TableRow>
                        ))}
                    </TableHeader>
                    <TableBody>
                        {isLoading ? (
                            Array.from({ length: 5 }, (_, i) => (
                                <TableRow key={i}>
                                    <TableCell colSpan={colCount}>
                                        <Skeleton className="h-5 w-full" />
                                    </TableCell>
                                </TableRow>
                            ))
                        ) : data.length === 0 ? (
                            <TableRow className="hover:bg-transparent">
                                <TableCell colSpan={colCount}>
                                    {empty ?? <EmptyState title="Nothing here yet" />}
                                </TableCell>
                            </TableRow>
                        ) : (
                            table.getRowModel().rows.map((row) => (
                                <TableRow
                                    key={row.id}
                                    data-state={row.getIsSelected() ? 'selected' : undefined}
                                    className={onRowClick ? 'cursor-pointer' : undefined}
                                    onClick={
                                        onRowClick ? () => onRowClick(row.original) : undefined
                                    }
                                >
                                    {row.getVisibleCells().map((cell) => (
                                        <TableCell key={cell.id}>
                                            {flexRender(
                                                cell.column.columnDef.cell,
                                                cell.getContext(),
                                            )}
                                        </TableCell>
                                    ))}
                                </TableRow>
                            ))
                        )}
                    </TableBody>
                </Table>
            </div>
            {hasMore && (
                <div className="mt-3 flex justify-center">
                    <Button
                        variant="outline"
                        size="sm"
                        onClick={onLoadMore}
                        disabled={isLoadingMore}
                    >
                        {isLoadingMore ? 'Loading...' : 'Load more'}
                    </Button>
                </div>
            )}
        </div>
    )
}
