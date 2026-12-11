$ErrorActionPreference = 'Stop'
[void][Reflection.Assembly]::LoadWithPartialName('System.Windows.Forms')
$utf8 = New-Object Text.UTF8Encoding($false)
$reader = New-Object IO.StreamReader([Console]::OpenStandardInput(), $utf8)
$writer = New-Object IO.StreamWriter([Console]::OpenStandardOutput(), $utf8)
$writer.AutoFlush = $true
function Reply($answer) {
    $writer.WriteLine((ConvertTo-Json -InputObject $answer -Depth 8 -Compress))
}
function Fingerprint($cell) {
    $content = ConvertTo-Json -InputObject @($cell.HasFormula, $cell.Formula, $cell.Value2) -Depth 4 -Compress
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [Convert]::ToBase64String($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($content))) } finally { $sha.Dispose() }
}
$excel = $null
$book = $null
try {
    $picker = New-Object Windows.Forms.OpenFileDialog
    $picker.Title = 'Choose the Excel workbook to receive barcodes'
    $picker.Filter = 'Excel workbook (*.xlsx;*.xlsm;*.xlsb;*.xls)|*.xlsx;*.xlsm;*.xlsb;*.xls'
    $picker.CheckFileExists = $true
    if ($picker.ShowDialog() -ne [Windows.Forms.DialogResult]::OK) { Reply @{error='No workbook selected.'}; exit }
    $excel = New-Object -ComObject Excel.Application
    $excel.AutomationSecurity = 3
    $excel.EnableEvents = $false
    $excel.Visible = $true
    $book = $excel.Workbooks.Open($picker.FileName, 0, $false)
    if ($book.ReadOnly) { throw 'The workbook is read-only. Close it in any other Excel window, then restart the receiver.' }
    Reply @{book=$book.Name}
    while ($null -ne ($line = $reader.ReadLine())) {
        try {
            $q = ConvertFrom-Json -InputObject $line
            if ($q.action -eq 'sheets') {
                $names = @()
                foreach ($s in $book.Worksheets) { if ($s.Visible -eq -1) { $names += [string]$s.Name } }
                Reply @{book=$book.Name; sheets=$names}
                continue
            }
            $s = $book.Worksheets.Item([string]$q.sheet)
            if ($s.Visible -ne -1) { throw 'Choose a visible worksheet.' }
            $row = [int]$q.row; $col = [int]$q.col
            if ($row -lt 1 -or $row -gt $s.Rows.Count -or $col -lt 1 -or $col -gt $s.Columns.Count) { throw 'That row or column does not exist in this worksheet.' }
            if ($q.action -eq 'cellText') {
                $cell = $s.Cells.Item($row,$col)
                $value = $cell.Value2
                if ($value -is [string]) { $text = $value }
                elseif ($null -eq $value) { $text = '' }
                else {
                    $text = [string]$cell.Text
                    if ($text -match '^#+$') { $text = [string]$value }
                }
                Reply @{text=$text}
            } elseif ($q.action -eq 'preview') {
                $rows = @()
                for ($r=$row; $r -le [Math]::Min($row+11,$s.Rows.Count); $r++) {
                    $cells = @()
                    for ($c=$col; $c -le [Math]::Min($col+5,$s.Columns.Count); $c++) {
                        $cell = $s.Cells.Item($r,$c)
                        $label = [string]$cell.Text
                        if ($label.Length -gt 100) { $label = $label.Substring(0,99) + [char]0x2026 }
                        $cells += @{text=$label; occupied=([bool]$cell.HasFormula -or $null -ne $cell.Value2); token=(Fingerprint $cell)}
                    }
                    $rows += ,$cells
                }
                Reply @{rows=$rows; maxRow=$s.Rows.Count; maxCol=$s.Columns.Count}
            } elseif ($q.action -eq 'write' -or $q.action -eq 'clear') {
                $cell = $s.Cells.Item($row,$col)
                if ($cell.MergeCells) { throw 'Merged cells are not supported. Select a regular cell.' }
                if ($cell.HasArray -or $cell.HasSpill -eq $true) { throw 'Select a cell outside the array formula.' }
                if ((Fingerprint $cell) -cne [string]$q.token -or (([bool]$cell.HasFormula -or $null -ne $cell.Value2) -and -not $q.replace)) {
                    Reply @{conflict=$true; error='This cell has changed or is not empty. Refresh the preview before scanning again.'}; continue
                }
                $oldFormula = $cell.Formula; $oldFormat = $cell.NumberFormat
                $oldValue = $cell.Value2; $hadFormula = [bool]$cell.HasFormula
                try {
                    if ($q.action -eq 'clear') {
                        [void]$cell.ClearContents()
                    } else {
                    $cell.NumberFormat = '@' 
                    $cell.Value2 = "'" + [string]$q.barcode
                    if ($cell.HasFormula -or [string]$cell.Value2 -cne [string]$q.barcode) { throw 'Excel did not store the barcode as exact text.' }
                    }
                    $book.Save()
                } catch {
                    $failure = $_
                    try {
                        if ($hadFormula) { $cell.NumberFormat=$oldFormat; $cell.Formula=$oldFormula }
                        elseif ($null -eq $oldValue) { [void]$cell.ClearContents(); $cell.NumberFormat=$oldFormat }
                        elseif ($oldValue -is [string]) { $cell.NumberFormat='@'; $cell.Value2="'" + $oldValue; $cell.NumberFormat=$oldFormat }
                        else { $cell.NumberFormat=$oldFormat; $cell.Value2=$oldValue }
                    } catch {}
                    throw $failure
                }
                Reply @{saved=$true}
            } else { throw 'Unsupported request.' }
        } catch { Reply @{error=$_.Exception.Message} }
    }
} catch { Reply @{error=$_.Exception.Message} }
finally {
    if ($null -ne $book) { try { $book.Close($false) } catch {} }
    if ($null -ne $excel) { try { $excel.Quit() } catch {} }
}
